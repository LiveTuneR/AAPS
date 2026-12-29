package app.aaps.plugins.source

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.objects.workflow.LoggingWorker
import app.aaps.core.objects.workflow.MetroWorkerCreator
import app.aaps.core.ui.compose.icons.IcGenericCgm
import app.aaps.core.utils.receivers.DataInbox
import app.aaps.core.utils.receivers.Inbox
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
import org.json.JSONArray
import org.json.JSONException

@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(510)
@SingleIn(AppScope::class)
@Inject
class PatchedSiAppPlugin(
    rh: ResourceHelper,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    config: Config,
    notificationManager: NotificationManager
) : AbstractBgSourcePlugin(
    PluginDescription()
        .mainType(PluginType.BGSOURCE)
        .composeContent { plugin ->
            BgSourceComposeContent(
                title = rh.gs(R.string.patched_si_app)
            )
        }
        .icon(IcGenericCgm)
        .pluginName(TextRef.AndroidRes(R.string.patched_si_app))
        .preferencesVisibleInSimpleMode(false)
        .description(TextRef.AndroidRes(R.string.description_source_patched_si_app)),
    ownPreferences = emptyList(),
    aapsLogger, rh, preferences, config, notificationManager
), BgSource {


    @AssistedInject
    class PatchedSiAppWorker(
        @Assisted context: Context,
        @Assisted params: WorkerParameters,
        aapsLogger: AAPSLogger,
        fabricPrivacy: FabricPrivacy,
        private val patchedSIAppPlugin: PatchedSiAppPlugin,
        private val persistenceLayer: PersistenceLayer,
        private val dataInbox: DataInbox
    ) : LoggingWorker(context, params, Dispatchers.IO, aapsLogger, fabricPrivacy) {

        /**
         * Metro builds this worker. The parameter names must match [MetroWorkerCreator],
         * because Metro matches assisted parameters by name and not only by type.
         */
        @AssistedFactory
        fun interface Factory : MetroWorkerCreator {

            override fun create(context: Context, params: WorkerParameters): PatchedSiAppWorker
        }

        override suspend fun doWorkAndLog(): Result =
            dataInbox.processAll(PatchedSiAppInbox, patchedSIAppPlugin.isEnabled(), aapsLogger) { processBundle(it) }

        @SuppressLint("CheckResult")
        private suspend fun processBundle(bundle: Bundle): Result {
            var ret = Result.success()
            val collection = bundle.getString("collection") ?: return Result.failure(workDataOf("Error" to "missing collection"))
            if (collection == "entries") {
                val data = bundle.getString("data")
                aapsLogger.debug(LTag.BGSOURCE, "Received SI App entries")
                if (!data.isNullOrEmpty()) {
                    try {
                        val jsonArray = JSONArray(data)
                        val readings = sortedMapOf<Long, GV>()
                        val conflicts = mutableSetOf<Long>()
                        val receivedAt = System.currentTimeMillis()
                        for (i in 0 until jsonArray.length()) {
                            val row = jsonArray.optJSONObject(i) ?: continue
                            if (row.optString("type") != "sgv") continue
                            val time = row.optLong("date", 0L)
                            val mgdl = row.optDouble("sgv", Double.NaN)
                            if (time !in 946_684_800_000L..receivedAt || !mgdl.isFinite() || mgdl <= 0.0 || time in conflicts) continue
                            val value = GV(
                                timestamp = time, value = mgdl, raw = null, noise = null,
                                trendArrow = TrendArrow.fromString(row.optString("direction", "NONE")),
                                sourceSensor = SourceSensor.SIBIONIC_UNKNOWN
                            )
                            // SI_APP and SIB_APP use the same schema. Keep intact history from a
                            // partially damaged page, but never choose between contradictory rows.
                            val prior = readings[time]
                            if (prior != null && (prior.value != value.value || prior.trendArrow != value.trendArrow)) {
                                conflicts.add(time)
                                readings.remove(time)
                            } else readings[time] = value
                        }
                        if (readings.isEmpty()) return Result.failure(workDataOf("Error" to "no valid SI readings"))
                        val glucoseValues = readings.values.toList()
                        try {
                            persistenceLayer.insertCgmSourceData(Sources.SiBionic, glucoseValues, emptyList(), null)
                        } catch (e: CancellationException) {
                            // The inbox puts this data back for the next run.
                            throw e
                        } catch (e: Exception) {
                            ret = Result.failure(workDataOf("Error" to e.toString()))
                        }
                    } catch (e: JSONException) {
                        aapsLogger.error("Exception: ", e)
                        ret = Result.failure(workDataOf("Error" to e.toString()))
                    }
                }
            } else {
                ret = Result.failure(workDataOf("Error" to "missing input data"))
            }
            return ret
        }
    }
}

object PatchedSiAppInbox : Inbox<Bundle>("si-app-bg", PatchedSiAppPlugin.PatchedSiAppWorker::class.java)
