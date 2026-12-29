package app.aaps.ui.compose.overview

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.changes.DeletionChange
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import app.aaps.core.data.diagnostics.EnergyRuntimeCounters
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.Instant
import kotlin.reflect.KClass

internal class SamsungActivityReader {
    private val source = DataOrigin("com.sec.android.app.shealth")
    private val streams = listOf(StepsRecord::class, HeartRateRecord::class)
    private var allowed = emptySet<KClass<out Record>>()
    private var token: String? = null
    private var history = ActivityHistory()
    private var checkedAt = 0L
    private var previous: ActivityWindow? = null

    private suspend fun access(client: HealthConnectClient): Set<KClass<out Record>> {
        val grants = client.permissionController.getGrantedPermissions()
        if (HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND !in grants) throw SecurityException()
        val types = streams.filter { HealthPermission.getReadPermission(it) in grants }.toSet()
        if (types.isEmpty()) throw SecurityException()
        return types
    }

    private fun row(record: Record, from: Long): Pair<String, ActivityRow?> {
        val id = record.metadata.id
        val item = when {
            record.metadata.dataOrigin != source -> null
            record is StepsRecord -> ActivityRow(id, record.startTime.toEpochMilli(),
                record.endTime.toEpochMilli(), steps = record.count)
            record is HeartRateRecord -> {
                // Only the latest valid sample is displayed. The rest expire before it, and
                // Health Connect replaces or deletes the whole record, never individual samples.
                val start = record.startTime.toEpochMilli()
                val end = record.endTime.toEpochMilli()
                val latest = record.samples.asSequence().filter {
                    val at = it.time.toEpochMilli()
                    at > from && at in start..end && it.beatsPerMinute > 0
                }.maxByOrNull { it.time }
                latest?.let { ActivityRow(id, start, end, pulse = listOf(it.time.toEpochMilli() to it.beatsPerMinute)) }
            }
            else -> null
        }
        return id to item
    }

    /** Request a cursor before the baseline. Replayed upserts replace rows by id. */
    suspend fun read(context: Context): ActivityWindow? {
        check(HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE)
        return read(HealthConnectClient.getOrCreate(context), System.currentTimeMillis())
    }

    private fun clearAccess() {
        allowed = emptySet()
        token = null
        history = ActivityHistory()
        previous = null
    }

    internal suspend fun read(client: HealthConnectClient, now: Long): ActivityWindow? = try {
        readWindow(client, now)
    } catch (denied: SecurityException) {
        clearAccess()
        throw denied
    }

    private suspend fun readWindow(client: HealthConnectClient, now: Long): ActivityWindow? {
        if (client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) !=
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE) throw SecurityException()
        val types = access(client)
        if (allowed.isNotEmpty() && types != allowed) clearAccess()
        val from = now - ActivityHistory.WINDOW
        val edits = mutableListOf<Pair<String, ActivityRow?>>()
        var cursor = token?.takeIf { allowed == types && checkedAt in from..now }
        if (cursor != null) {
            var pages = 0
            do {
                currentCoroutineContext().ensureActive()
                EnergyRuntimeCounters.add("activity.hc.deltaPages")
                val delta = client.getChanges(checkNotNull(cursor))
                if (delta.changesTokenExpired || (++pages == 4 && delta.hasMore)) {
                    cursor = null
                    break
                }
                for (change in delta.changes) when (change) {
                    is DeletionChange -> edits.add(change.recordId to null)
                    is UpsertionChange -> edits.add(row(change.record, from))
                }
                cursor = delta.nextChangesToken
            } while (delta.hasMore)
        }
        val baseline = cursor == null
        if (baseline) {
            edits.clear()
            EnergyRuntimeCounters.add("activity.hc.baselines")
            cursor = client.getChangesToken(ChangesTokenRequest(types, setOf(source)))
            val range = TimeRangeFilter.between(Instant.ofEpochMilli(from), Instant.ofEpochMilli(now))
            for (type in types) {
                var page: String? = null
                var count = 0
                do {
                    currentCoroutineContext().ensureActive()
                    check(++count <= 4)
                    val result = client.readRecords(ReadRecordsRequest(type, range,
                        dataOriginFilter = setOf(source), pageToken = page))
                    for (record in result.records) edits.add(row(record, from))
                    page = result.pageToken
                } while (!page.isNullOrEmpty())
            }
        }
        currentCoroutineContext().ensureActive()
        if (access(client) != types) throw SecurityException()
        currentCoroutineContext().ensureActive()
        val nextHistory = if (baseline) ActivityHistory() else history
        val result = nextHistory.update(now, edits)
        history = nextHistory
        allowed = types
        checkedAt = now
        token = cursor
        if (!baseline && result == previous) return null
        previous = result
        return result
    }
}
