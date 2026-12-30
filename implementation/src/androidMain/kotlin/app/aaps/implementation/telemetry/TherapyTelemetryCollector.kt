package app.aaps.implementation.telemetry

import app.aaps.core.data.model.*
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.pump.PumpDiagnostics
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.collectResilient
import app.aaps.core.interfaces.rx.events.EventPumpStatusChanged
import app.aaps.core.interfaces.rx.events.EventBucketedDataCreated
import app.aaps.core.interfaces.rx.events.EventAutosensCalculationFinished
import app.aaps.core.interfaces.rx.events.EventLoopUpdateGui
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.rx.weardata.WearActivityEvidence
import kotlinx.coroutines.flow.merge
import app.aaps.core.interfaces.telemetry.TherapyEventType
import app.aaps.core.interfaces.telemetry.TherapyTelemetry
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.StringKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import app.aaps.core.interfaces.rx.events.EventAPSCalculationFinished
import app.aaps.core.interfaces.telemetry.ApsTelemetryFields
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import java.util.concurrent.atomic.AtomicBoolean

@SingleIn(AppScope::class)
@Inject
class TherapyTelemetryCollector(
    val telemetry: TherapyTelemetry,
    private val persistence: PersistenceLayer,
    private val profileFunction: ProfileFunction,
    private val activePlugin: ActivePlugin,
    private val loop: () -> Loop,
    private val preferences: Preferences,
    private val rxBus: RxBus,
    private val logger: AAPSLogger
) {
    private val started=AtomicBoolean()
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val settingsLock=Mutex()

    fun stop() {
        scope.cancel()
        WearActivityEvidence.phone.clear()
        telemetry.stop()
    }

    fun start() {
        if (!started.compareAndSet(false,true)) return
        telemetry.start()
        // A separate observer of existing messages. Never replay a packet into the automation inputs.
        merge(
            rxBus.toFlow(EventData.ActionHeartRate::class),
            rxBus.toFlow(EventData.ActionStepsRate::class)
        ).collectResilient(scope, logger, LTag.CORE, start = CoroutineStart.UNDISPATCHED) { event ->
            val now = System.currentTimeMillis()
            val sample = WearActivityEvidence.phone.accept(event, now)
            if (sample == null) {
                unclockedWearSample(event, now)?.let { telemetry.record(TherapyEventType.ACTIVITY, it) }
                return@collectResilient
            }
            val pulse = event is EventData.ActionHeartRate
            telemetry.record(TherapyEventType.ACTIVITY, JSONObject()
                .put("source", "WEAR_DIRECT")
                .put("activityState", if (pulse) "HEART_SAMPLE" else "STEP_OBSERVED")
                .put("usedForDosing", false)
                .put("eventTimestamp", sample.measuredAt)
                .put("sentAt", sample.sentAt)
                .put("receivedAt", sample.receivedAt)
                .put("windowMs", sample.duration)
                .put(if (pulse) "averageBpm" else "stepsPrevious5m", sample.value))
        }
        scope.launch {
            try { settings("PROCESS_START"); pumpState() }
            catch (error: Exception) { logger.error(LTag.CORE,"Telemetry startup snapshot failed type=${error.javaClass.simpleName}") }
        }
        val observed = ObservedLoopResult(telemetry)
        rxBus.toFlow(EventAutosensCalculationFinished::class).collectResilient(
            scope, logger, LTag.CORE, start = CoroutineStart.UNDISPATCHED
        ) { event ->
            val cache = event.cache ?: return@collectResilient
            telemetry.record(TherapyEventType.CALCULATION, JSONObject()
                .put("stage", "AUTOSENS").put("published", true).put("triggeredByNewBG", event.triggeredByNewBG)
                .put("adsCacheHits", cache.hits).put("adsCacheMisses", cache.misses)
                .put("bucketBgTimestamp", cache.bucket).put("calculationMs", cache.calculationMs))
        }
        // A stored minute can leave the calculation grid unchanged. Log that distinction on the
        // existing completion signal, without starting another calculation or reading the database.
        rxBus.toFlow(EventBucketedDataCreated::class).collectResilient(
            scope, logger, LTag.CORE, start = CoroutineStart.UNDISPATCHED
        ) {
            val point = activePlugin.activeIobCobCalculator.ads.lastBg() ?: return@collectResilient
            if (point.sourceSensor == SourceSensor.AIDEX) {
                telemetry.record(TherapyEventType.CGM_STAGE, JSONObject()
                    .put("stage", "GRID").put("rawBgTimestamp", point.timestamp)
                    .put("glucoseMgdl", point.recalculated).put("gridBeforeSmoothing", point.value)
                    .put("smoothed", point.smoothed != null).put("calibrated", point.calibrated != null))
            }
        }
        rxBus.toFlow(EventAPSCalculationFinished::class).collectResilient(
            scope, logger, LTag.CORE, start = CoroutineStart.UNDISPATCHED
        ) {
            val result = activePlugin.activeAPS?.lastAPSResult ?: return@collectResilient
            val key = "observed:" + java.util.UUID.randomUUID().toString()
            val inputs = ApsTelemetryFields.inputs(result)
            val decision = ApsTelemetryFields.decision(result)
            // Only enrich the observer's private copy, never the active APS result.
            PostMealShadow.estimate(inputs, decision)?.let { decision.put("postMealShadow", it) }
            telemetry.record(TherapyEventType.APS_INPUT, inputs, correlationId = key)
            telemetry.record(TherapyEventType.APS_DECISION, decision, correlationId = key)
            observed.calculation(result, key)
            observed.observe(loop().lastRun)
        }
        rxBus.toFlow(EventLoopUpdateGui::class).collectResilient(
            scope, logger, LTag.CORE, start = CoroutineStart.UNDISPATCHED
        ) {
            observed.observe(loop().lastRun)
        }
        app.aaps.core.keys.TherapyPreferenceFlows.observe(preferences).forEach { (name,flow) ->
            var previous=flow.value
            flow.drop(1).collectResilient(scope,logger,LTag.CORE,start=CoroutineStart.UNDISPATCHED) { value ->
                telemetry.record(TherapyEventType.SETTINGS_CHANGE,JSONObject().put("setting",name).put("oldValue",previous)
                    .put("newValue",value).put("source","PREFERENCE_FLOW"))
                previous=value
                settings("PREFERENCE_CHANGE")
            }
        }
        persistence.observeChanges(GV::class).collectResilient(scope,logger,LTag.CORE,start=CoroutineStart.UNDISPATCHED) { values ->
            values.forEach { value ->
                telemetry.record(TherapyEventType.CGM,JSONObject().put("rawBgTimestamp",value.timestamp).put("glucoseMgdl",value.value)
                    .put("raw",value.raw ?: JSONObject.NULL).put("noise",value.noise ?: JSONObject.NULL).put("isValid",value.isValid)
                    .put("trend",value.trendArrow.name).put("sourceSensor",value.sourceSensor.name).put("rowId",value.id).put("version",value.version)
                    .put("displayUnits",preferences.get(StringKey.GeneralUnits))
                    .put("metadataOnly",JSONObject.NULL)
                    .put("changeClassification","UNKNOWN")
                    .put("cgmAgeMs",System.currentTimeMillis()-value.timestamp))
            }
        }
        persistence.observeChanges(CA::class).collectResilient(scope,logger,LTag.CORE,start=CoroutineStart.UNDISPATCHED) { list -> list.forEach {
            timeline("CARBS",it.id,it.version,it.timestamp,it.isValid,JSONObject().put("carbs",it.amount).put("durationMs",it.duration))
        } }
        persistence.observeChanges(BS::class).collectResilient(scope,logger,LTag.CORE,start=CoroutineStart.UNDISPATCHED) { list -> list.forEach {
            timeline(it.type.name,it.id,it.version,it.timestamp,it.isValid,JSONObject().put("amountU",it.amount).put("insulinType",it.iCfg?.insulinLabel ?: JSONObject.NULL)
                .put("diaHours",it.iCfg?.dia ?: JSONObject.NULL).put("peakMinutes",it.iCfg?.peak ?: JSONObject.NULL).put("pumpId",it.ids.pumpId ?: JSONObject.NULL)
                .put("temporaryId",it.ids.temporaryId ?: JSONObject.NULL).put("model",it.ids.pumpType?.name ?: JSONObject.NULL))
        } }
        persistence.observeChanges(TB::class).collectResilient(scope,logger,LTag.CORE,start=CoroutineStart.UNDISPATCHED) { list -> list.forEach {
            timeline("TBR",it.id,it.version,it.timestamp,it.isValid,JSONObject().put("rate",it.rate).put("isAbsolute",it.isAbsolute).put("durationMs",it.duration))
        } }
        persistence.observeChanges(EB::class).collectResilient(scope,logger,LTag.CORE,start=CoroutineStart.UNDISPATCHED) { list -> list.forEach {
            timeline("EXTENDED_BOLUS",it.id,it.version,it.timestamp,it.isValid,JSONObject().put("amountU",it.amount).put("durationMs",it.duration))
        } }
        persistence.observeChanges(TT::class).collectResilient(scope,logger,LTag.CORE,start=CoroutineStart.UNDISPATCHED) { list -> list.forEach {
            timeline("TEMP_TARGET",it.id,it.version,it.timestamp,it.isValid,JSONObject().put("targetLow",it.lowTarget).put("targetHigh",it.highTarget).put("durationMs",it.duration))
        } }
        persistence.observeChanges(EPS::class).collectResilient(scope,logger,LTag.CORE,start=CoroutineStart.UNDISPATCHED) { list -> list.forEach {
            timeline("EFFECTIVE_PROFILE",it.id,it.version,it.timestamp,it.isValid,JSONObject())
        }; settings("EFFECTIVE_PROFILE") }
        persistence.observeChanges(PS::class).collectResilient(scope,logger,LTag.CORE,start=CoroutineStart.UNDISPATCHED) { list -> list.forEach {
            timeline("PROFILE_SWITCH",it.id,it.version,it.timestamp,it.isValid,JSONObject())
        }; settings("PROFILE_SWITCH") }
        persistence.observeChanges(TE::class).collectResilient(scope,logger,LTag.CORE,start=CoroutineStart.UNDISPATCHED) { list -> list.forEach {
            timeline(it.type.name,it.id,it.version,it.timestamp,it.isValid,JSONObject())
        } }
        rxBus.toFlow(EventPumpStatusChanged::class).collectResilient(scope,logger,LTag.CORE,start=CoroutineStart.UNDISPATCHED) {
            pumpState()
        }
        rxBus.toFlow(app.aaps.core.interfaces.rx.events.EventQueueChanged::class).collectResilient(scope,logger,LTag.CORE,start=CoroutineStart.UNDISPATCHED) {
            pumpState()
        }
    }

    private fun pumpState() {
        val pump=activePlugin.activePump
        val state = JSONObject().put("model",pump.model().name).put("connected",pump.isConnected())
            .put("initialized",pump.isInitialized()).put("suspended",pump.isSuspended()).put("lastCommunication",pump.lastDataTime.value)
            .put("reservoirPumpUnits",pump.reservoirLevel.value?.cU ?: JSONObject.NULL).put("battery",pump.batteryLevel.value ?: JSONObject.NULL)
        telemetry.record(TherapyEventType.PUMP_STATE, state.withDriverSnapshot(pump.selectedActivePump() as? PumpDiagnostics))
    }

    private fun timeline(type: String,id: Long,version: Int,timestamp: Long,valid: Boolean,values: JSONObject) {
        telemetry.record(TherapyEventType.THERAPY_EVENT,values.put("type",type).put("rowId",id).put("version",version)
            .put("eventTimestamp",timestamp).put("isValid",valid),correlationId="history:$type:$id:$version")
    }

    private suspend fun settings(source: String) = settingsLock.withLock {
        val profile=profileFunction.getProfile()
        val json=JSONObject().put("source",source).put("profileAvailable",profile!=null)
        val values=JSONArray()
        app.aaps.core.keys.TherapyPreferenceFlows.observe(preferences).forEach { (name,flow) -> values.put(JSONObject().put("setting",name).put("newValue",flow.value)) }
        json.put("changes",values).put("settingsSchemaVersion",1)
        val pump=activePlugin.activePump.pumpDescription
        json.put("pumpModel",pump.pumpType.name).put("bolusIncrement",pump.bolusStep).put("basalIncrement",pump.basalStep)
            .put("basalMaximumRate",pump.basalMaximumRate).put("basalMinimumRate",pump.basalMinimumRate)
            .put("maxTempAbsolute",pump.maxTempAbsolute).put("maxTempPercent",pump.maxTempPercent)
        profile?.let {
            fun values(array: Array<app.aaps.core.interfaces.profile.Profile.ProfileValue>) = JSONArray().apply {
                array.forEach { row -> put(JSONObject().put("seconds",row.timeAsSeconds).put("value",row.value)) }
            }
            json.put("profilePercentage",it.percentage).put("timeshift",it.timeshift).put("basalSchedule",values(it.getBasalValues()))
                .put("isfSchedule",values(it.getIsfsMgdlValues())).put("crSchedule",values(it.getIcsValues()))
                .put("targetSchedule",JSONArray().apply { it.getSingleTargetsMgdl().forEach { row ->
                    put(JSONObject().put("seconds",row.timeAsSeconds).put("value",row.value)
                        .put("low",it.getTargetLowMgdlTimeFromMidnight(row.timeAsSeconds))
                        .put("high",it.getTargetHighMgdlTimeFromMidnight(row.timeAsSeconds)))
                } })
                .put("diaHours",it.iCfg?.dia ?: JSONObject.NULL).put("insulinType",it.iCfg?.insulinLabel ?: JSONObject.NULL)
                .put("peakMinutes",it.iCfg?.peak ?: JSONObject.NULL)
        }
        telemetry.record(TherapyEventType.SETTINGS_SNAPSHOT,json)
    }
}
