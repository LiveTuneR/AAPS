package app.aaps.implementation.telemetry

import org.json.JSONObject
import java.io.File
import java.util.TreeMap
import java.util.TreeSet

/**
 * Retrospective only. Runs while exporting existing records, never in the APS or a timer.
 * The target is anchored to the CGM timestamp, like the first point of the graph.
 * Error = CGM minus scenario in mg/dL. A missing point has no value and no error.
 */
internal class ForecastAudit {
    private class Sample(val mgdl: Double, val sensor: String, val session: String) {
        var conflict = false
        var segment = 0
    }

    private class Run(val decision: Long, val session: String, val points: IntArray, val shadow: PostMealShadow.Snapshot?) {
        var count = 1
        var conflict = false
    }

    private data class Event(val version: Long, val at: Long, val valid: Boolean)
    private val samples = TreeMap<Long, Sample>()
    private val runs = TreeMap<Long, Run>()
    private val events = types.associateWith { hashMapOf<Long, Event>() }
    private val clockChanges = TreeSet<Long>()

    fun accept(record: JSONObject) {
        val data = record.optJSONObject("data") ?: return
        val t = data.optLong("rawBgTimestamp", -1)
        when (record.optString("type")) {
            "CGM" -> {
                if (t <= 0 || data.optBoolean("metadataOnly")) return
                val value = data.optDouble("glucoseMgdl", Double.NaN)
                val src = data.optString("sourceSensor")
                val session = record.optString("sessionId")
                val sample = samples.getOrPut(t) { Sample(value, src, session) }
                if (!data.optBoolean("isValid", true) || !value.isFinite() || value <= 0 ||
                    sample.mgdl != value || sample.sensor != src || sample.session != session)
                    sample.conflict = true
            }
            "APS_DECISION" -> {
                if (data.optString("algorithm") != "SMB" || t <= 0) return
                val at = data.optLong("decisionTimestamp", -1)
                val session = record.optString("sessionId")
                val previous = runs[t]
                // Do not pick a later decision because its forecasts look better or are longer.
                if (previous != null) {
                    previous.count++
                    if (session != previous.session || at == previous.decision) previous.conflict = true
                    if (at >= previous.decision) return
                }
                val paths = data.optJSONObject("predictions")?.takeUnless { data.optBoolean("stoppedEarly") }
                val values = IntArray(horizons.size * lanes.size)
                lanes.forEachIndexed { column, key ->
                    val series = paths?.optJSONArray(key) ?: return@forEachIndexed
                    horizons.forEachIndexed { index, minutes ->
                        val point = series.optDouble(minutes / 5, Double.NaN)
                        if (point in 39.0..401.0 && point == point.toInt().toDouble())
                            values[index * lanes.size + column] = point.toInt()
                    }
                }
                val shadow = if (paths == null) null else data.optJSONObject("postMealShadow")?.let(PostMealShadow::read)
                runs[t] = Run(at, session, values, shadow).also {
                    it.count = previous?.count ?: 1
                    it.conflict = previous?.conflict ?: false
                }
            }
            "THERAPY_EVENT" -> {
                val type = data.optString("type")
                val rows = events[type] ?: return
                val id = data.optLong("rowId", -1)
                val time = data.optLong("eventTimestamp", -1)
                val version = data.optLong("version", 0)
                if (id < 0 || time <= 0 || (rows[id]?.version ?: -1) > version) return
                val valid = data.optBoolean("isValid", true) && when (type) {
                    "CARBS" -> data.optDouble("carbs", 0.0) > 0
                    "TBR" -> true
                    else -> data.optDouble("amountU", 0.0) > 0
                }
                rows[id] = Event(version, time, valid)
            }
            "CLOCK_CHANGE" -> record.optLong("timestampUtc", -1).takeIf { it > 0 }?.let(clockChanges::add)
        }
    }

    private fun status(t: Long, run: Run, target: Long, end: Long): String {
        if (run.conflict) return "REPEATED_IDENTITY"
        if (run.decision < t || run.decision - t > 90_000L) return "STALE_INPUT"
        if (target > end) return "PENDING"
        val first = samples[t] ?: return "MISSING_INPUT"
        val last = samples[target] ?: return "MISSING_TARGET"
        if (first.conflict || last.conflict) return "CONFLICT"
        if (first.session != run.session || first.session != last.session || first.sensor != last.sensor) return "SOURCE_CHANGE"
        if (clockChanges.higher(t)?.let { it <= target } == true) return "CLOCK_CHANGE"
        if (first.segment != last.segment) return "GAP"
        return "OBSERVED"
    }

    fun write(file: File, from: Long, to: Long, cadenceMs: Long?) {
        var previous: Sample? = null
        var previousAt = 0L
        var segment = 0
        val maxGap = (cadenceMs?.takeIf { it in 1..300_000 } ?: 60_000L) * 3 / 2
        samples.forEach { (t, sample) ->
            val prev = previous
            if (prev == null || prev.conflict || sample.conflict || t - previousAt > maxGap ||
                prev.sensor != sample.sensor || prev.session != sample.session) segment++
            sample.segment = segment
            previous = sample
            previousAt = t
        }
        val times = types.map { kind -> events.getValue(kind).values.filter { it.valid }.mapTo(TreeSet()) { it.at } }
        file.bufferedWriter().use { out ->
            out.appendLine("sample_ms,decision_ms,attempts,horizon_min,target_ms,status,actual_mgdl," +
                "cob_mgdl,cob_error_mgdl,uam_mgdl,uam_error_mgdl,iob_mgdl,iob_error_mgdl,zt_mgdl,zt_error_mgdl," +
                "later_carbs_record,later_normal_record,later_smb_record,later_tbr_record," +
                "shadow_revision,shadow_origin,shadow_source,carb_age_min,shadow_mgdl,shadow_error_mgdl")
            for ((t, run) in runs) {
                if (t !in from..to || t > Long.MAX_VALUE - 3_600_000L) continue
                horizons.forEachIndexed { index, minutes ->
                    val target = t + minutes * 60_000L
                    val status = status(t, run, target, to)
                    val actual = if (status == "OBSERVED") samples.getValue(target).mgdl else null
                    out.appendLine(buildString {
                        append("$t,${run.decision},${run.count},$minutes,$target,$status,")
                        if (actual != null) append(actual)
                        lanes.indices.forEach { j ->
                            val value = run.points[index * lanes.size + j]
                            append(',')
                            if (!run.conflict && value > 0) append(value)
                            append(',')
                            if (value > 0 && actual != null) append(actual - value)
                        }
                        times.forEach { values ->
                            append(',')
                            if (actual != null) append(if (values.higher(run.decision)?.let { it <= target } == true) 1 else 0)
                        }
                        val shadow = run.shadow
                        val value = shadow?.values?.get(index)
                        if (run.conflict || shadow == null || value == null || !value.isFinite() ||
                            run.points[index * lanes.size + lanes.indexOf(shadow.source)] == 0) {
                            append(",,,,,,")
                        } else {
                            append(",${PostMealShadow.REVISION},${shadow.origin},${shadow.source},${shadow.age},$value,")
                            if (actual != null) append(actual - value)
                        }
                    })
                }
            }
        }
    }

    private companion object {
        val lanes = listOf("COB", "UAM", "IOB", "ZT")
        val horizons = PostMealShadow.horizons
        val types = listOf("CARBS", "NORMAL", "SMB", "TBR")
    }
}
