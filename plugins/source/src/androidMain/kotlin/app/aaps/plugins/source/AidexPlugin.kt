package app.aaps.plugins.source

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.receivers.Intents
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventRefreshOverview
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.interfaces.LongNonPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.objects.workflow.LoggingWorker
import app.aaps.core.objects.workflow.MetroWorkerCreator
import app.aaps.core.ui.compose.icons.IcGenericCgm
import app.aaps.plugins.source.compose.BgSourceComposeContent
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers

// Local notification state only. It must not be restored on a different phone or synced.
internal enum class AidexStatusKey(override val key: String) : LongNonPreferenceKey {
    PendingFaultTime("aidex_pending_fault_time");

    override val defaultValue = 0L
    override val exportable = false
}

@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(450)
@SingleIn(AppScope::class)
@Inject
class AidexPlugin(
    rh: ResourceHelper,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    config: Config,
    notificationManager: NotificationManager,
) : AbstractBgSourcePlugin(
    PluginDescription()
        .mainType(PluginType.BGSOURCE)
        .composeContent { plugin ->
            BgSourceComposeContent(
                title = rh.gs(R.string.aidex)
            )
        }
        .icon(IcGenericCgm)
        .pluginName(TextRef.AndroidRes(R.string.aidex))
        .preferencesVisibleInSimpleMode(false)
        .description(TextRef.AndroidRes(R.string.description_source_aidex)),
    ownPreferences = AidexStatusKey.entries,
    aapsLogger, rh, preferences, config, notificationManager
), BgSource {

    companion object {
        const val LUMI_CHANNEL = "aaps.lumi.channel"
        const val LUMI_KIND = "aaps.lumi.kind"
        const val LUMI_HEAD = "aaps.lumi.head"
    }

    // Keep an outstanding warning across a process restart, even if the first input is history.
    // Never use this time for glucose storage or for the age of the current CGM reading.
    private var storedFaultTime = preferences.get(AidexStatusKey.PendingFaultTime).coerceIn(0L, System.currentTimeMillis())
    private var lastStatusTime = storedFaultTime
    @Volatile
    private var _hasSensorError = lastStatusTime > 0L

    // Per-condition "already-notified" latches: prevent re-posting the same notification on every
    // BG event while the underlying sensor flag stays true. Reset when the flag clears.
    private val notified = mutableSetOf<NotificationId>()

    override fun hasSensorError(): Boolean = _hasSensorError

    // Lumi sends both the live point and older gap fills on this channel. A late successful
    // write must not dismiss a more recent fault. Keep status updates and notification latches
    // together, without holding this lock during database IO.
    private var cleanNotifications = false
    private data class DisplayPoint(val timestamp: Long, val value: Double, val trend: TrendArrow)
    @Volatile private var lastDisplayed: DisplayPoint? = null

    @Synchronized
    private fun updateSensorStatus(
        time: Long, expired: Boolean = false, error: Boolean = false, stabilizing: Boolean = false,
        replace: Boolean = false, lost: Boolean = false
    ) {
        val fault = expired || error || stabilizing || replace || lost
        val older = time < lastStatusTime
        if (older && !fault) return
        lastStatusTime = maxOf(time, lastStatusTime)
        // The first good reading (including after a process restart) clears stale system
        // notifications. Do not lock the notification manager five times for each normal minute.
        if (!fault && cleanNotifications) return
        if (fault) lastDisplayed = null
        cleanNotifications = false
        _hasSensorError = fault
        // Save the fault independently from the notification. A failed side effect must be retried
        // on the next applicable event, not fail the whole chain of unrelated queued CGM readings.
        val pending = if (fault) lastStatusTime else 0L
        if (storedFaultTime != pending) {
            try {
                preferences.put(AidexStatusKey.PendingFaultTime, pending)
                storedFaultTime = pending
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                app.aaps.core.data.diagnostics.EnergyRuntimeCounters.add("aidex.statusStorageError")
                aapsLogger.error(LTag.BGSOURCE, "AiDEX could not save sensor status", failure)
            }
        }
        // A delayed warning can add a reason, but cannot clear any newer active one.
        val complete = handleSensorNotifications(expired, error, stabilizing, replace, lost, preserveExisting = older)
        cleanNotifications = !fault && complete && storedFaultTime == pending
    }


    @AssistedInject
    class AidexWorker(
        @Assisted context: Context,
        @Assisted params: WorkerParameters,
        aapsLogger: AAPSLogger,
        fabricPrivacy: FabricPrivacy,
        private val aidexPlugin: AidexPlugin,
        private val persistenceLayer: PersistenceLayer,
        private val rxBus: RxBus
    ) : LoggingWorker(context, params, Dispatchers.IO, aapsLogger, fabricPrivacy) {

        /**
         * Metro builds this worker. The parameter names must match [MetroWorkerCreator],
         * because Metro matches assisted parameters by name and not only by type.
         */
        @AssistedFactory
        fun interface Factory : MetroWorkerCreator {

            override fun create(context: Context, params: WorkerParameters): AidexWorker
        }

        @SuppressLint("CheckResult")
        override suspend fun doWorkAndLog(): Result {
            var ret = Result.success()

            if (!aidexPlugin.isEnabled()) return Result.success(workDataOf("Result" to "Plugin not enabled"))
            val timestamp = inputData.getLong(Intents.AIDEX_TIMESTAMP, 0)
            // Measure delayed input separately from the receiver. The delay can include queue time.
            // These counters never determine admission, freshness, timestamps or the loop trigger.
            val receivedAt = System.currentTimeMillis()
            val delayed = timestamp > 0L && receivedAt - timestamp >= 60_000L
            fun countDelayed(outcome: String) {
                if (delayed) app.aaps.core.data.diagnostics.EnergyRuntimeCounters.add("aidex.ageAtLeast60s.$outcome")
            }
            val bgType = inputData.getString(Intents.AIDEX_BG_TYPE)?.trim()?.lowercase()
            val bgValue = inputData.getDouble(Intents.AIDEX_BG_VALUE, 0.0)
            val bgSlopeName = inputData.getString(Intents.AIDEX_BG_SLOPE_NAME)
            val bgValueTarget = when (bgType) {
                "mg/dl"  -> bgValue
                "mmol/l" -> bgValue * Constants.MMOLL_TO_MGDL
                else     -> Double.NaN
            }

            val sensorExpired = inputData.getBoolean(Intents.AIDEX_SENSOR_EXPIRED, false)
            val sensorError = inputData.getBoolean(Intents.EXTRA_SENSOR_ERROR, false)
            val sensorStabling = inputData.getBoolean(Intents.EXTRA_SENSOR_STABILIZING, false)
            val replaceSensor = inputData.getBoolean(Intents.EXTRA_REPLACE_SENSOR, false)
            val signalLost = inputData.getBoolean(Intents.EXTRA_SIGNAL_LOST, false)

            // Same millisecond clock as the sender. Never reinterpret seconds as milliseconds
            // or promote an old point to "now". Status-only faults still reach notifications.
            val validTime = timestamp in 946_684_800_000L..receivedAt
            val fault = sensorExpired || sensorError || replaceSensor || signalLost || sensorStabling
            if (fault) aidexPlugin.updateSensorStatus(if (validTime) timestamp else receivedAt,
                sensorExpired, sensorError, sensorStabling, replaceSensor, signalLost)
            val isValidValue = validTime && bgValueTarget.isFinite() && bgValueTarget > 0 && !fault

            if (isValidValue) {
                val lumi = inputData.getBoolean(LUMI_CHANNEL, false)
                val kind = inputData.getString(LUMI_KIND)
                val head = inputData.getLong(LUMI_HEAD, 0L)
                // RC5 only emitted NONE for gap fills. RC6 also names the live sample
                // that opened the gap. A damaged or contradictory tag is never promoted.
                val repair = lumi && (kind == "history" || (kind == null && bgSlopeName == "NONE"))
                if (lumi && when (kind) {
                        null      -> bgSlopeName != "NONE" && TrendArrow.fromString(bgSlopeName) == TrendArrow.NONE
                        "live"    -> timestamp != head || TrendArrow.fromString(bgSlopeName) == TrendArrow.NONE
                        "history" -> bgSlopeName != "NONE" || head <= timestamp || head > receivedAt
                        else      -> true
                    }) {
                    app.aaps.core.data.diagnostics.EnergyRuntimeCounters.add("lumi.invalidEnvelope")
                    return Result.success(workDataOf("Result" to "Lumi metadata rejected"))
                }
                if (repair) {
                    val stored = try {
                        LumiHistoryBuffer(applicationContext.noBackupFilesDir).offer(timestamp, bgValueTarget, head, receivedAt)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { false }
                    app.aaps.core.data.diagnostics.EnergyRuntimeCounters.add(if (stored) "lumi.historyQueued" else "lumi.historyRejected")
                    // Never reset a warning or emit an overview / database change for history alone.
                    return Result.success(workDataOf("Result" to if (stored) "History pending" else "History rejected"))
                }
                val glucoseValues = mutableListOf<GV>()
                glucoseValues += GV(
                    timestamp = timestamp,
                    value = bgValueTarget,
                    raw = null,
                    noise = null,
                    trendArrow = TrendArrow.fromString(bgSlopeName),
                    sourceSensor = SourceSensor.AIDEX
                )
                val point = DisplayPoint(timestamp, bgValueTarget, glucoseValues.single().trendArrow)
                var persisted = false
                try {
                    val waiting = if (!lumi) emptyList() else try {
                        LumiHistoryBuffer(applicationContext.noBackupFilesDir).before(timestamp, receivedAt)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        app.aaps.core.data.diagnostics.EnergyRuntimeCounters.add("lumi.historyReadError")
                        emptyList()
                    }
                    val result = if (waiting.isEmpty()) {
                        persistenceLayer.insertCgmSourceData(Sources.Aidex, glucoseValues, emptyList(), null)
                    } else try {
                        persistenceLayer.insertCgmSourceData(Sources.Aidex, glucoseValues + waiting.map { it.gv() }, emptyList(), null)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        // A rollback must not withhold the valid head. Retry just the head; leave the journal intact.
                        app.aaps.core.data.diagnostics.EnergyRuntimeCounters.add("lumi.batchRollback")
                        persistenceLayer.insertCgmSourceData(Sources.Aidex, glucoseValues, emptyList(), null)
                    }
                    persisted = true
                    if (lumi && result.inserted.any { it.timestamp == timestamp && it.isValid }) {
                        try {
                            (applicationContext as? app.aaps.core.interfaces.telemetry.LumiObservationOwner)
                                ?.onLumiCommit(glucoseValues.single(), result.inserted.toList())
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { app.aaps.core.data.diagnostics.EnergyRuntimeCounters.add("lumi.commitObserverError") }
                    }
                    if (waiting.isNotEmpty() && result.inserted.any { it.timestamp == timestamp }) {
                        try {
                            val done = result.historyHandled.toSet()
                            LumiHistoryBuffer(applicationContext.noBackupFilesDir).acknowledge(waiting.filter { it.time in done }, receivedAt)
                            app.aaps.core.data.diagnostics.EnergyRuntimeCounters.add("lumi.historyRestored", result.inserted.count { it.timestamp in done }.toLong())
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { app.aaps.core.data.diagnostics.EnergyRuntimeCounters.add("lumi.historyAckError") }
                    }
                    aidexPlugin.updateSensorStatus(timestamp)
                    if (delayed) countDelayed(when {
                        result.inserted.isNotEmpty() -> "inserted"
                        result.updated.isNotEmpty()  -> "updated"
                        else                         -> "unchanged"
                    })
                    // Skip only redundant display work. Persistence, sensor status, and the CGM
                    // transaction that drives the loop always run first, even for identical broadcasts.
                    val latest = aidexPlugin.lastDisplayed
                    val changesDisplay = latest == null || (point.timestamp >= latest.timestamp && point != latest)
                    if (result.inserted.isNotEmpty() || result.updated.isNotEmpty() || changesDisplay) {
                        try {
                            rxBus.send(EventRefreshOverview("AidexPlugin"))
                            // Lumi sends the current reading before filling older gaps. A change to history
                            // still redraws the graph but must not evict the current display watermark.
                            if (changesDisplay) aidexPlugin.lastDisplayed = point
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (e: Exception) {
                            // This row is already committed. A failed display event must not mark the
                            // WorkManager chain failed and lose subsequent, independently valid readings.
                            aidexPlugin.lastDisplayed = null
                            app.aaps.core.data.diagnostics.EnergyRuntimeCounters.add("aidex.displayError")
                            aapsLogger.error(LTag.BGSOURCE, "AiDEX overview refresh failed after storage", e)
                        }
                    } else app.aaps.core.data.diagnostics.EnergyRuntimeCounters.add("aidex.duplicateDisplaySkipped")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    countDelayed(if (persisted) "afterWriteError" else "storageError")
                    aapsLogger.error(LTag.BGSOURCE, "AiDEX input failed, persisted=$persisted", e)
                    ret = Result.failure(workDataOf("Error" to if (persisted) "AiDEX status" else "AiDEX storage"))
                }
            } else {
                countDelayed("invalid")
                aapsLogger.warn(LTag.BGSOURCE, "Ignored AiDEX sample: validTime=$validTime, knownUnits=${bgValueTarget.isFinite()}, fault=$fault")
            }

            return ret
        }
    }

    @VisibleForTesting
    internal fun handleSensorNotifications(
        sensorExpired: Boolean,
        sensorError: Boolean,
        sensorStabling: Boolean,
        replaceSensor: Boolean,
        signalLost: Boolean,
        preserveExisting: Boolean = false
    ): Boolean {
        var complete = true
        fun report(active: Boolean, id: NotificationId, message: Int, level: NotificationLevel, minutes: Int) {
            if ((active && id in notified) || (!active && preserveExisting)) return
            try {
                if (active) {
                    aapsLogger.warn(LTag.BGSOURCE, "AiDEX sensor status: $id")
                    notificationManager.post(id = id, textRef = TextRef.AndroidRes(message), level = level, validMinutes = minutes)
                    notified.add(id)
                } else {
                    // Even if dismiss fails, a subsequent recurrence must still be able to alert.
                    notified.remove(id)
                    notificationManager.dismiss(id)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                complete = false
                app.aaps.core.data.diagnostics.EnergyRuntimeCounters.add("aidex.notificationError")
                aapsLogger.error(LTag.BGSOURCE, "AiDEX notification failed for $id, active=$active", failure)
            }
        }
        report(sensorExpired, NotificationId.AIDEX_SENSOR_EXPIRED, R.string.aidex_sensor_expired, NotificationLevel.IMPORTANT, 60)
        report(replaceSensor, NotificationId.AIDEX_REPLACE_SENSOR, R.string.aidex_sensor_replace, NotificationLevel.NORMAL, 120)
        report(sensorError, NotificationId.AIDEX_SENSOR_ERROR, R.string.aidex_sensor_error, NotificationLevel.IMPORTANT, 60)
        report(sensorStabling, NotificationId.AIDEX_SENSOR_STABILIZING, R.string.aidex_sensor_stabilizing, NotificationLevel.NORMAL, 60)
        report(signalLost, NotificationId.AIDEX_SIGNAL_LOST, R.string.aidex_signal_lost, NotificationLevel.NORMAL, 30)
        return complete
    }
}
