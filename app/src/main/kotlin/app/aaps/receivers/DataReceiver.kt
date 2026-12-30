package app.aaps.receivers

import android.content.Context
import android.content.Intent
import android.provider.Telephony
import androidx.annotation.VisibleForTesting
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import app.aaps.core.data.diagnostics.EnergyRuntimeCounters
import app.aaps.core.interfaces.telemetry.TherapyEventType
import app.aaps.core.interfaces.telemetry.TherapyTelemetryOwner
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.receivers.Intents
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.objects.workflow.MetroBroadcastReceiver
import app.aaps.core.utils.extensions.copyBoolean
import app.aaps.core.utils.extensions.copyDouble
import app.aaps.core.utils.extensions.copyLong
import app.aaps.core.utils.extensions.copyString
import app.aaps.core.utils.receivers.DataInbox
import app.aaps.core.utils.receivers.incomingDataWorkRequest
import app.aaps.implementation.receivers.KeepAliveWorker
import app.aaps.plugins.source.AidexPlugin
import app.aaps.plugins.source.DexcomInbox
import app.aaps.plugins.source.GlimpPlugin
import app.aaps.plugins.source.MM640gInbox
import app.aaps.plugins.source.PatchedSiAppInbox
import app.aaps.plugins.source.PatchedSinoAppInbox
import app.aaps.plugins.source.PoctechInbox
import app.aaps.plugins.source.SyaiInbox
import app.aaps.plugins.source.TomatoPlugin
import app.aaps.plugins.source.XdripInbox
import app.aaps.plugins.source.instara.InstaraInbox
import app.aaps.plugins.sync.smsCommunicator.SmsInbox
import dev.zacsweers.metro.HasMemberInjections
import dev.zacsweers.metro.Inject

// Metro reads this class now that interop is on for `:app`. It is `open`, so it has to say its injected
// fields are meant to be filled - Metro will not infer that for a subclassable type.
@HasMemberInjections
open class DataReceiver : MetroBroadcastReceiver() {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var dataInbox: DataInbox
    @Inject lateinit var fabricPrivacy: FabricPrivacy
    @Inject lateinit var workManager: WorkManager

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        processIntent(context, intent)
    }

    @VisibleForTesting
    fun processIntent(context: Context, intent: Intent) {
        val bundle = intent.extras ?: return
        val receivedAt = if (intent.action == Intents.AIDEX_NEW_BG_ESTIMATE) System.currentTimeMillis() else null
        // Do not unpack or log every extra, including identifiers and glucose values, on each minute.
        aapsLogger.debug(LTag.CORE, "onReceive ${intent.action}")
        when (intent.action) {
            Intents.ACTION_NEW_BG_ESTIMATE            ->
                dataInbox.putAndEnqueue(XdripInbox, bundle)

            Intents.POCTECH_BG                        ->
                dataInbox.putAndEnqueue(PoctechInbox, bundle)

            Intents.GLIMP_BG                          ->
                enqueueInline(
                    GlimpPlugin.GlimpWorker::class.java,
                    Data.Builder().also {
                        it.copyDouble("mySGV", bundle)
                        it.copyString("myTrend", bundle)
                        it.copyLong("myTimestamp", bundle)
                    }.build()
                )

            Intents.TOMATO_BG                         ->
                enqueueInline(
                    TomatoPlugin.TomatoWorker::class.java,
                    Data.Builder().also {
                        it.copyDouble("com.fanqies.tomatofn.Extras.BgEstimate", bundle)
                        it.copyLong("com.fanqies.tomatofn.Extras.Time", bundle)
                    }.build()
                )

            Intents.NS_EMULATOR                       ->
                dataInbox.putAndEnqueue(MM640gInbox, bundle)

            Intents.OTTAI_APP, Intents.OTTAI_APP_CN,
            Intents.SYAI_APP                          ->
                dataInbox.putAndEnqueue(SyaiInbox, bundle)

            Intents.SI_APP, Intents.SIB_APP           ->
                dataInbox.putAndEnqueue(PatchedSiAppInbox, bundle)

            Intents.SINO_APP                          ->
                dataInbox.putAndEnqueue(PatchedSinoAppInbox, bundle)

            Intents.INSTARA_APP                       ->
                dataInbox.putAndEnqueue(InstaraInbox, bundle)

            Telephony.Sms.Intents.SMS_RECEIVED_ACTION ->
                dataInbox.putAndEnqueue(SmsInbox, bundle)

            Intents.DEXCOM_BG, Intents.DEXCOM_G7_BG   ->
                dataInbox.putAndEnqueue(DexcomInbox, bundle)

            Intents.AIDEX_NEW_BG_ESTIMATE             ->
                enqueueInline(
                    AidexPlugin.AidexWorker::class.java,
                    Data.Builder().also {
                        it.copyLong(Intents.AIDEX_TIMESTAMP, bundle)
                        // Rebuild these keys locally. A declared origin can restrict handling,
                        // but can never override fault, value, freshness or duplicate checks.
                        if (bundle.getString("com.microtechmd.cgms.aidex.SourceApp") == "Lumiflex") {
                            val kind = bundle.getString("com.microtechmd.cgms.aidex.SampleKind")
                            it.putBoolean(AidexPlugin.LUMI_CHANNEL, true)
                            if (kind != null) {
                                it.putString(AidexPlugin.LUMI_KIND, if (kind == "live" || kind == "history") kind else "invalid")
                                it.putLong(AidexPlugin.LUMI_HEAD, bundle.getLong("com.microtechmd.cgms.aidex.LiveTime", 0L))
                            }
                        }
                        // Only the two short protocol tokens are needed by AidexWorker. Drop a
                        // malformed token as a whole; never truncate one into a valid unit.
                        it.putString(Intents.AIDEX_BG_TYPE, bundle.getString(Intents.AIDEX_BG_TYPE)?.takeIf { unit -> unit.length <= 64 })
                        it.copyDouble(Intents.AIDEX_BG_VALUE, bundle)
                        it.putString(Intents.AIDEX_BG_SLOPE_NAME, bundle.getString(Intents.AIDEX_BG_SLOPE_NAME)?.takeIf { trend -> trend.length <= 64 })
                        it.copyBoolean(Intents.AIDEX_SENSOR_EXPIRED, bundle)
                        it.copyBoolean(Intents.EXTRA_SENSOR_ERROR, bundle)
                        it.copyBoolean(Intents.EXTRA_SENSOR_STABILIZING, bundle)
                        it.copyBoolean(Intents.EXTRA_REPLACE_SENSOR, bundle)
                        it.copyBoolean(Intents.EXTRA_SIGNAL_LOST, bundle)
                    }.build()
                )

        }

        // Verify KeepAlive is running
        // Sometimes the schedule fail
        KeepAliveWorker.scheduleIfNotRunning(context, aapsLogger, fabricPrivacy)
        // Sender-declared send times are diagnostic only.
        if (receivedAt != null) {
            try {
                if (bundle.getString("com.microtechmd.cgms.aidex.SourceApp") == "Lumiflex") {
                    val sample = bundle.getLong(Intents.AIDEX_TIMESTAMP, 0L)
                    val sent = bundle.getLong("com.microtechmd.cgms.aidex.SentAt", 0L)
                    if (sample > 0 && sample <= sent && sent <= receivedAt) {
                        if (sent - sample >= 60_000L) EnergyRuntimeCounters.add("lumiflex.receivedSentAgeAtLeast60s")
                        EnergyRuntimeCounters.duration("lumiflex.sampleToSend", sent - sample)
                        EnergyRuntimeCounters.duration("lumiflex.sendToReceive", receivedAt - sent)
                        // Diagnostic timestamps only. The worker payload and the ordering of writes stay unchanged.
                        (context.applicationContext as? TherapyTelemetryOwner)?.therapyTelemetry?.record(
                            TherapyEventType.CGM_STAGE,
                            org.json.JSONObject().put("source", "LUMIFLEX").put("stage", "RECEIVED")
                                .put("rawBgTimestamp", sample).put("sentAt", sent).put("receivedAt", receivedAt)
                        )
                    } else EnergyRuntimeCounters.add("lumiflex.invalidTiming")
                }
            } catch (_: RuntimeException) {
                EnergyRuntimeCounters.add("lumiflex.invalidTiming")
            }
        }
    }

    private fun enqueueInline(worker: Class<out ListenableWorker>, data: Data) {
        workManager.enqueueUniqueWork(
            INLINE_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            incomingDataWorkRequest(worker, data)
        )
    }

    companion object {

        // Shared unique-work name for receivers whose payloads inline into Data;
        // preserves the serialization the original DataWorkerStorage.enqueue used.
        // Only for a few short values: Data is limited to 10 KB, and a longer text from another app would
        // crash AAPS. A source that sends such a text needs an inbox.
        private const val INLINE_WORK_NAME = "data"
    }
}
