package app.aaps.ui.compose.overview

import android.content.Context
import app.aaps.core.interfaces.telemetry.LegacyApexRecords
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.time.Instant
import kotlin.reflect.KClass

internal enum class ActivityAccess { READY, PERMISSION_REQUIRED, UNAVAILABLE, NO_DATA, EXPIRED, ERROR, AVAILABLE }

internal data class ActivitySummary(
    val startMs: Long,
    val endMs: Long,
    val readMs: Long,
    val firstReceivedMs: Long,
    val steps: Long?,
    val averageBpm: Double?,
    val workoutType: Int? = null,
    val samsungHealth: Boolean = false
) {
    // Match the old post-workout and signal windows. Never present an old result as a new reading.
    val expiresMs: Long get() = minOf(endMs + 2 * 3_600_000L, readMs + 15 * 60_000L)
    fun validAt(now: Long): Boolean =
        startMs > 0 && startMs < endMs && endMs <= readMs && readMs <= now && now < expiresMs
}

internal data class ActivitySnapshot(val access: ActivityAccess, val exercise: ActivitySummary? = null) {
    fun visibleAt(now: Long): ActivitySummary? =
        exercise?.takeIf { access == ActivityAccess.AVAILABLE && it.validAt(now) }
}

/** Only an explicit foreground action reaches this reader. No job, periodic subscription or therapy hooks. */
internal class ActivityContextRepository(private val context: Context) {
    val permissions = setOf(
        HealthPermission.getReadPermission(ExerciseSessionRecord::class),
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class)
    )

    suspend fun read(): ActivitySnapshot = withContext(Dispatchers.IO) {
        try {
            if (HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE)
                return@withContext ActivitySnapshot(ActivityAccess.UNAVAILABLE)
            val client = HealthConnectClient.getOrCreate(context)
            if (!client.permissionController.getGrantedPermissions().containsAll(permissions))
                return@withContext ActivitySnapshot(ActivityAccess.PERMISSION_REQUIRED)
            val now = Instant.now()
            val range = TimeRangeFilter.between(now.minusSeconds(86_400L), now)
            val exercise = client.all(ExerciseSessionRecord::class, range)
                .filter { it.startTime < it.endTime && it.endTime <= now && it.metadata.lastModifiedTime <= now }
                .maxByOrNull { it.endTime } ?: return@withContext ActivitySnapshot(ActivityAccess.NO_DATA)
            if (exercise.endTime <= now.minusSeconds(7_200L))
                return@withContext ActivitySnapshot(ActivityAccess.EXPIRED)

            val origin = exercise.metadata.dataOrigin.packageName
            if (origin.isBlank() || exercise.metadata.id.isBlank()) return@withContext ActivitySnapshot(ActivityAccess.NO_DATA)
            val from = exercise.startTime
            val to = exercise.endTime
            val interval = TimeRangeFilter.between(from, to)
            val steps = client.all(StepsRecord::class, interval)
                .filter { it.metadata.dataOrigin.packageName == origin && it.startTime >= from && it.endTime <= to }
                .distinctBy { it.metadata.id }
                .sortedBy { it.startTime }
            // Avoid adding partially overlapping intervals from the same origin.
            val safeSteps = if (steps.isEmpty() || steps.zipWithNext().any { (x, y) -> x.endTime > y.startTime }) null
                else steps.sumOf { it.count }.takeIf { it > 0 }
            val bpm = client.all(HeartRateRecord::class, interval)
                .filter { it.metadata.dataOrigin.packageName == origin }
                .flatMap { it.samples }
                .filter { it.time >= from && it.time < to }
                .distinctBy { it.time }
                .map { it.beatsPerMinute.toDouble() }.average().takeIf { it.isFinite() && it > 0 }

            currentCoroutineContext().ensureActive()
            if (!client.permissionController.getGrantedPermissions().containsAll(permissions))
                return@withContext ActivitySnapshot(ActivityAccess.PERMISSION_REQUIRED)
            // Read only the original receipt time of a record just returned by Health Connect.
            // A cached exercise, step count or pulse can never provide a result on its own.
            val cached = (context.applicationContext as? LegacyApexRecords)?.legacyActivityReceipts()
            val read = System.currentTimeMillis()
            val start = from.toEpochMilli()
            val first = firstReceipt(cached, exercise.metadata.id, origin, start, read)
            val result = ActivitySummary(
                start, to.toEpochMilli(), read, first, safeSteps, bpm,
                workoutType = exercise.exerciseType,
                samsungHealth = origin == "com.sec.android.app.shealth"
            )
            if (result.validAt(read)) ActivitySnapshot(ActivityAccess.AVAILABLE, result)
            else ActivitySnapshot(ActivityAccess.EXPIRED)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SecurityException) {
            ActivitySnapshot(ActivityAccess.PERMISSION_REQUIRED)
        } catch (_: Exception) {
            ActivitySnapshot(ActivityAccess.ERROR)
        } catch (_: LinkageError) {
            ActivitySnapshot(ActivityAccess.UNAVAILABLE)
        }
    }

    private suspend fun <T : Record> HealthConnectClient.all(type: KClass<T>, range: TimeRangeFilter): List<T> {
        val records = mutableListOf<T>()
        val seen = hashSetOf<String>()
        var token: String? = null
        do {
            currentCoroutineContext().ensureActive()
            val result = readRecords(ReadRecordsRequest(type, range, pageToken = token))
            records.addAll(result.records)
            token = result.pageToken
            if (!token.isNullOrEmpty()) check(seen.add(token) && seen.size < 20)
        } while (!token.isNullOrEmpty())
        return records
    }
}

internal fun firstReceipt(raw: String?, id: String, origin: String, start: Long, now: Long): Long {
    if (raw == null || raw.length > 512_000) return now
    return try {
        val events = JSONArray(raw)
        if (events.length() > 256) return now
        for (i in 0 until events.length()) {
            val row = events.optJSONObject(i) ?: continue
            if (row.optString("id") == id && row.optString("sourcePackage") == origin && row.optLong("start") == start) {
                val receipt = row.optLong("received")
                if (receipt in start..now) return receipt
            }
        }
        now
    } catch (_: Exception) { now }
}
