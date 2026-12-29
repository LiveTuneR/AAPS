package app.aaps.implementation.telemetry

import org.json.JSONObject
import java.io.File

/** Joins explicit decision correlations; never guesses an insulin result from the nearest glucose. */
internal class TherapyMinuteSummary {
    private val rows = sortedMapOf<Long, JSONObject>()
    private data class Key(val session: String, val correlation: String)
    private class Attempt(val timestamp: Long) {
        val fields = JSONObject()
        var decision = false
        var dispatch = false
        var result = false
        var conflict = false
        var requestId: String? = null

        fun reported(data: JSONObject, field: String) {
            result = true
            val id = data.optString("requestId").takeIf { it.isNotBlank() && it != "null" }
            if (id != null && requestId != null && requestId != id) conflict = true
            if (id != null) requestId = id
            val amount = data.optDouble(field, Double.NaN)
            val failedDefault = amount == 0.0 && data.has("success") &&
                !data.optBoolean("success") && !data.optBoolean("enacted")
            if (!amount.isFinite() || amount < 0 || failedDefault || data.optBoolean("queued") || data.optBoolean("ambiguous")) return
            val earlier = fields.optDouble("smbDelivered", Double.NaN)
            // The queue and the loop can report the same operation. Never add those numbers.
            if (earlier.isFinite() && kotlin.math.abs(earlier - amount) > 0.000001) conflict = true
            if (!conflict) fields.put("smbDelivered", amount)
        }

        val evidence get() = when {
            conflict -> "CONFLICT"
            fields.has("smbDelivered") -> "REPORTED"
            result -> "UNRESOLVED"
            dispatch -> "REQUESTED"
            fields.optDouble("smbRequested", 0.0) > 0 -> "PROPOSED"
            else -> "DECISION"
        }
    }

    private val byKey = hashMapOf<Key, Attempt>()
    private val attempts = hashMapOf<Long, MutableList<Attempt>>()
    private var pump: JSONObject? = null
    private var settings: JSONObject? = null
    private var activity: JSONObject? = null

    fun accept(record: JSONObject) {
        val type = record.getString("type")
        val data = record.getJSONObject("data")
        when (type) {
            "PUMP_STATE" -> { if (data.has("connected")) pump = data; return }
            "SETTINGS_SNAPSHOT" -> { settings = data; return }
            "ACTIVITY" -> {
                if (data.optString("source") != "WEAR_DIRECT") activity = data
                return
            }
            "CGM", "CALCULATION" -> {
                val timestamp = data.optLong("rawBgTimestamp", data.optLong("inputTimestamp", -1))
                if (timestamp < 0 || data.optBoolean("metadataOnly") || !data.optBoolean("isValid", true)) return
                val row = rows.getOrPut(timestamp) { JSONObject().put("timestamp", timestamp) }
                if (type == "CALCULATION") {
                    copy(data, row, listOf("calculationMs"))
                    return
                }
                copy(data, row, listOf("glucoseMgdl", "displayGlucose", "delta", "trend"))
                row.put("sample", true)
                if (data.optString("displayUnits") == "mmol" && !data.isNull("glucoseMgdl")) row.put("displayGlucose", data.getDouble("glucoseMgdl") / 18.0)
                else if (data.optString("displayUnits") == "mg/dl") row.put("displayGlucose", data.opt("glucoseMgdl"))
                pump?.let { copy(it, row, listOf("battery", "connected", "reservoirPumpUnits")) }
                settings?.let { copy(it, row, listOf("profileName", "profilePercentage")) }
                activity?.let { row.put("activityState", it.opt("activityState")) }
                return
            }
            "APS_INPUT", "APS_DECISION", "CONSTRAINT", "SMB_REQUEST" -> Unit
            "PUMP_RESULT" -> if (data.optString("commandType") !in smbCommands) return
            else -> return
        }
        val key = record.optString("correlationId").takeIf { it.isNotBlank() && it != "null" }
            ?.let { Key(record.optString("sessionId"), it) }
        val attempt = if (type == "APS_INPUT" || type == "APS_DECISION") {
            val t = data.optLong("rawBgTimestamp", data.optLong("inputTimestamp", -1))
            if (t < 0) return
            val existing = key?.let { byKey[it] }
            if (existing != null && existing.timestamp != t) {
                existing.conflict = true
                return
            }
            existing ?: Attempt(t).also {
                attempts.getOrPut(t) { mutableListOf() }.add(it)
                if (key != null) byKey[key] = it
            }
        } else key?.let { byKey[it] } ?: return
        val out = attempt.fields
        when (type) {
            "APS_INPUT", "APS_DECISION" -> {
                if (type == "APS_DECISION") attempt.decision = true
                copy(data, out, decisionFields)
                if (data.has("glucoseMgdl")) out.put("apsGlucose", data.opt("glucoseMgdl"))
                data.optJSONObject("decisionSnapshot")?.let { copy(it, out, decisionFields) }
                if (!record.isNull("generation")) out.put("loopGeneration", record.opt("generation"))
            }
            "CONSTRAINT" -> copy(data, out, listOf("smbConstrained", "tbrConstrained"))
            "SMB_REQUEST" -> {
                attempt.dispatch = true
                if (!out.has("smbRequested")) out.put("smbRequested", data.opt("smbRequested"))
            }
            "PUMP_RESULT" -> attempt.reported(data, if (data.optString("commandType") == "SMB") "smbDelivered" else "reportedDeliveredU")
        }
    }

    // One CGM sample may be reused for several decisions. Select a whole attempt, never
    // splice a new generation or zero proposal onto a previous pump response.
    private fun selected(list: List<Attempt>): Attempt? {
        val actionable = list.filter { it.result || it.dispatch }
        if (actionable.size > 1) return null
        return actionable.singleOrNull() ?: list.lastOrNull { it.fields.optDouble("smbRequested", 0.0) > 0 }
            ?: list.lastOrNull { it.decision } ?: list.lastOrNull()
    }

    private fun render(row: JSONObject, attempt: Attempt?, list: List<Attempt>): String {
        fun value(key: String): Any? = when (key) {
            "decisionCount" -> list.count { it.decision }
            "selectedAttempt" -> attempt?.let { list.indexOf(it) + 1 }
            "smbEvidence" -> attempt?.evidence ?: if (list.isNotEmpty()) "MULTIPLE" else null
            "smbDelivered" -> if (attempt?.conflict == true) null else attempt?.fields?.opt(key)
            else -> attempt?.fields?.opt(key) ?: row.opt(key)
        }
        return columns.values.joinToString(",") { csv(value(it)) }
    }

    fun write(file: File, from: Long, to: Long, details: File? = null) {
        val header = columns.keys.joinToString(",")
        file.bufferedWriter().use { writer ->
            writer.appendLine(header)
            rows.forEach { (t, row) ->
                if (t in from..to && row.optBoolean("sample")) {
                    val list = attempts[t].orEmpty()
                    writer.appendLine(render(row, selected(list), list))
                }
            }
        }
        details?.bufferedWriter()?.use { writer ->
            writer.appendLine(header)
            attempts.toSortedMap().forEach { (t, list) ->
                if (t in from..to) {
                    val row = rows[t] ?: JSONObject().put("timestamp", t)
                    list.forEach { attempt -> writer.appendLine(render(row, attempt, list)) }
                }
            }
        }
    }

    private fun copy(source: JSONObject, target: JSONObject, keys: List<String>) {
        keys.filter { source.has(it) }.forEach { target.put(it,source.opt(it)) }
    }

    companion object {
        val columns = linkedMapOf("timestamp" to "timestamp", "glucose_mgdl" to "glucoseMgdl", "display_glucose" to "displayGlucose",
            "delta" to "delta", "trend" to "trend", "target" to "target", "temp_target" to "tempTarget", "basal_profile" to "scheduledBasal",
            "tbr_rate" to "tbrRate", "tbr_remaining" to "tbrRemaining", "iob" to "iob", "basal_iob" to "basalIob", "bolus_iob" to "bolusIob",
            "cob" to "cob", "carbs_recent" to "carbs", "profile_isf" to "profileIsf", "dynamic_isf" to "currentDynamicIsf",
            "dosing_isf" to "dosingIsf", "future_isf" to "futureIsf", "cr" to "cr", "tdd" to "weightedTdd",
            "dynisf_factor" to "dynIsfAdjustmentFactor", "autoisf_factor" to "autoIsfFactor", "insulin_req" to "insulinReq", "smb_eligible" to "smbEligible", "smb_wait" to "smbWaiting",
            "smb_requested" to "smbRequested", "smb_constrained" to "smbConstrained", "smb_delivered" to "smbDelivered",
            "tbr_constrained" to "tbrConstrained", "loop_generation" to "loopGeneration", "calculation_ms" to "calculationMs",
            "pump_connected" to "connected", "pump_reservoir_pump_units" to "reservoirPumpUnits", "pump_battery" to "battery",
            "activity_state" to "activityState", "profile_name" to "profileName", "profile_percentage" to "profilePercentage",
            "decision_count" to "decisionCount", "attempt" to "selectedAttempt", "decision_ms" to "decisionTimestamp",
            "aps_glucose_mgdl" to "apsGlucose", "smb_evidence" to "smbEvidence", "min_pred_mgdl" to "minPredBgMgdl",
            "min_guard_mgdl" to "minGuardBgMgdl", "eventual_mgdl" to "eventualBgMgdl", "smb_block" to "blockReason",
            "smb_below_step" to "belowStep", "smb_at_limit" to "atSizeLimit", "iob_limited" to "iobLimited")
        private val smbCommands = setOf("SMB", "SMB_BOLUS")
        private val decisionFields = columns.values - setOf("timestamp", "glucoseMgdl", "displayGlucose", "smbDelivered",
            "smbConstrained", "tbrConstrained", "connected", "reservoirPumpUnits", "battery", "loopGeneration", "calculationMs")
        private fun csv(value: Any?): String {
            if (value==null || value==JSONObject.NULL) return ""
            val text=value.toString()
            val safe=if (text.firstOrNull() in listOf('=','+','@','\t','\r') || text.startsWith('-') && text.toDoubleOrNull()==null) "'$text" else text
            return "\"${safe.replace("\"","\"\"")}\""
        }
    }
}
