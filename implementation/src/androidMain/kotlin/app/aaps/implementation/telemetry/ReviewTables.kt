package app.aaps.implementation.telemetry

import org.json.JSONObject
import app.aaps.core.interfaces.rx.weardata.EventData
import java.io.BufferedWriter

/** Older peers do not send a sensor time. Keep their aggregate separate from live movement.
 * The six step windows overlap, so retain just the five-minute packet. */
internal fun unclockedWearSample(event: EventData, receivedAt: Long): JSONObject? {
    val data = JSONObject().put("source", "WEAR_DIRECT").put("activityState", "NO_SAMPLE_TIME")
        .put("receivedAt", receivedAt).put("usedForDosing", false)
    return when (event) {
        is EventData.ActionHeartRate -> if (event.lastSampleAt == 0L && event.duration > 0 &&
            event.beatsPerMinute.isFinite() && event.beatsPerMinute > 0)
            data.put("sentAt", event.timestamp).put("averageBpm", event.beatsPerMinute).put("windowMs", event.duration) else null
        is EventData.ActionStepsRate -> if (event.lastStepAt == 0L && event.duration == 300_000L && event.steps5min >= 0)
            data.put("sentAt", event.timestamp).put("stepsPrevious5m", event.steps5min).put("windowMs", event.duration) else null
        else -> null
    }
}

/** Project the existing time-filtered, deduplicated stream without loading another copy into memory. */
internal class ReviewTables(writers: Map<String, BufferedWriter>) {
    private val activity = writers.getValue("activity.csv")
    private val battery = writers.getValue("battery.csv")
    private val energy = writers.getValue("energy-runtime.jsonl")
    private val timing = writers.getValue("cgm-timing.csv")

    init {
        activity.appendLine("recorded_ms,source,event,measured_ms,received_ms,pulse_bpm,heart_ms,steps,step_ms,window_ms,motion,label,observed_ms,used_for_dosing,sent_ms")
        battery.appendLine("recorded_ms,source,measured_ms,percent,plugged,charging,hr_enabled,steps_enabled,samsung_enabled,session")
        timing.appendLine("recorded_ms,stage,sample_ms,glucose_mgdl,sent_ms,received_ms,decision_ms,cob_row_ms,age_ms,session,grid_before_smoothing_mgdl,smoothed,calibrated,delta_mgdl_5m,short_delta_mgdl_5m,long_delta_mgdl_5m,repairs,used_for_dosing,calculation_ms,reason")
    }

    private fun cell(item: Any?): String = when (item) {
        is Number -> if (item.toDouble().isFinite()) item.toString() else ""
        is Boolean -> item.toString()
        is String -> if (item.isNotEmpty() && item.length <= 96 && item.first().isLetterOrDigit() &&
            item.all { it.isLetterOrDigit() || it == '_' || it == '-' }) item else ""
        else -> ""
    }

    private fun row(target: BufferedWriter, vararg fields: Any?) = target.appendLine(fields.joinToString(",") { cell(it) })

    fun accept(record: JSONObject) {
        val data = record.getJSONObject("data")
        val at = record.getLong("timestampUtc")
        val session = record.optString("sessionId")
        when (val type = record.optString("type")) {
            "ACTIVITY" -> row(activity, at, data.opt("source"), data.opt("activityState"), data.opt("eventTimestamp"),
                data.opt("receivedAt"), data.opt("averageBpm") ?: data.opt("bpm"), data.opt("heartAt"),
                data.opt("stepsPrevious5m") ?: data.opt("steps"), data.opt("stepAt"), data.opt("windowMs") ?: data.opt("stepWindowMs"),
                data.opt("state"), data.opt("outcome"), data.opt("observedAt"), data.opt("usedForDosing"), data.opt("sentAt"))
            "ENERGY" -> {
                row(battery, at, data.opt("source"), data.opt("measuredAt"), data.opt("percent"), data.opt("plugged"),
                    data.opt("charging"), data.opt("pulseEnabled"), data.opt("stepsEnabled"), data.opt("samsungEnabled"), session)
                energy.appendLine(record.toString())
            }
            "CGM", "CGM_STAGE", "APS_INPUT" -> {
                if (data.optBoolean("metadataOnly")) return
                val sample = data.optLong("rawBgTimestamp", -1)
                val end = data.optLong("decisionTimestamp", data.optLong("receivedAt", at))
                val age = if (sample in 1..end) end - sample else null
                val stage = when (type) {
                    "CGM_STAGE" -> data.opt("stage")
                    "APS_INPUT" -> "APS_INPUT"
                    else -> if (data.optBoolean("isValid", true)) "STORED" else "INVALIDATED"
                }
                row(timing, at, stage, sample.takeIf { it > 0 }, data.opt("glucoseMgdl"), data.opt("sentAt"),
                    data.opt("receivedAt"), data.opt("decisionTimestamp"), data.opt("cobRowTimestamp"), age, session,
                    data.opt("gridBeforeSmoothing"), data.opt("smoothed"), data.opt("calibrated"),
                    data.opt("delta"), data.opt("shortAvgDelta"), data.opt("longAvgDelta"), data.opt("historyCount"),
                    data.opt("usedForDosing"), data.opt("calculationMs"), data.opt("reason"))
            }
        }
    }
}
