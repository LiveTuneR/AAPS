package app.aaps.ui.compose.overview

import app.aaps.core.data.diagnostics.EnergyRuntimeCounters
import app.aaps.core.interfaces.rx.weardata.WearActivityEvidence
import app.aaps.core.interfaces.telemetry.TherapyEventType
import app.aaps.core.interfaces.telemetry.TherapyTelemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The existing collector records individual measurements. Record only label changes and feedback here. */
object WatchActivityJournal {
    fun start(scope: CoroutineScope, telemetry: TherapyTelemetry) = scope.launch {
        var last: WearActivityEvidence.Motion? = null
        var previousAt = 0L
        WearActivityEvidence.phone.state.collect { snapshot ->
            val now = System.currentTimeMillis()
            val fresh = snapshot.fresh(now)
            val latest = listOfNotNull(fresh.step, fresh.heart).maxByOrNull { it.receivedAt } ?: return@collect
            if (last != fresh.motion || latest.receivedAt - previousAt !in 0L until 120_000L) {
                val data = evidence(fresh, now).put("activityState", "WATCH_OBSERVATION")
                    .put("eventTimestamp", latest.measuredAt).put("receivedAt", latest.receivedAt)
                telemetry.record(TherapyEventType.ACTIVITY, data)
                EnergyRuntimeCounters.add("activity.watch.transitions")
            }
            previousAt = latest.receivedAt
            last = fresh.motion
        }
    }

    internal enum class Label { MISSED, FALSE_POSITIVE, CONFIRMED }
    internal fun mark(telemetry: TherapyTelemetry, label: Label) {
        val now = System.currentTimeMillis()
        val data = evidence(WearActivityEvidence.phone.state.value.fresh(now), now)
            .put("activityState", "USER_LABEL").put("outcome", label.name)
        telemetry.record(TherapyEventType.ACTIVITY, data)
    }

    internal fun evidence(snapshot: WearActivityEvidence.Snapshot, now: Long) =
        JSONObject().put("source", "WEAR_SHADOW").put("usedForDosing", false)
            .put("observedAt", now).put("state", snapshot.motion.name)
            .put("heartAt", snapshot.heart?.measuredAt).put("heartWindowMs", snapshot.heart?.duration)
            .put("referenceBpm", snapshot.reference).put("averageBpm", snapshot.heart?.value)
            .put("stepAt", snapshot.step?.measuredAt).put("stepsPrevious5m", snapshot.step?.value)
            .put("stepWindowMs", snapshot.step?.duration)
}
