package app.aaps.implementation.telemetry

import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.min

/**
 * A diagnostic forecast made from one already completed calculation. No history queries,
 * timers or control outputs. A carb record is a time anchor, never proof of a meal.
 */
internal object PostMealShadow {
    const val REVISION = 1
    val horizons = listOf(15, 30, 60)
    private val trendWeights = horizons.map { 3.0 * (1.0 - exp(-it / 15.0)) }

    fun estimate(input: JSONObject, result: JSONObject): JSONObject? {
        if (input.optString("algorithm") != "SMB" || result.optString("algorithm") != "SMB" ||
            result.opt("stoppedEarly") != false) return null
        val sample = input.optLong("rawBgTimestamp", -1)
        val at = input.optLong("decisionTimestamp", -1)
        val carbsAt = input.optLong("lastCarbTimestamp", -1)
        if (sample <= 0 || at < sample || at - sample > 90_000L ||
            result.optLong("rawBgTimestamp", -1) != sample || result.optLong("decisionTimestamp", -1) != at ||
            carbsAt <= 0 || carbsAt > at || at - carbsAt > 4 * 3_600_000L) return null
        val glucose = input.number("glucoseMgdl")?.takeIf { it in 39.0..401.0 } ?: return null
        val cob = input.number("cob")?.takeIf { it >= 0.0 } ?: return null
        val delta = input.number("delta") ?: return null
        val short = input.number("shortAvgDelta") ?: return null
        val source = if (cob > 0) "COB" else "UAM"
        val series = result.optJSONObject("predictions")?.optJSONArray(source) ?: return null

        // Both backward-looking changes are in mg/dL per 5 min. Ignore conflicting signs.
        // Integrate an exponentially fading trend (15 min time constant), then give
        // equal weight to the recorded scenario. Never lift an already low endpoint.
        val trend = when {
            delta > 0 && short > 0 -> minOf(delta, short)
            delta < 0 && short < 0 -> maxOf(delta, short)
            else -> 0.0
        }
        val points = JSONObject()
        horizons.forEachIndexed { index, minutes ->
            val base = (series.opt(minutes / 5) as? Number)?.toDouble() ?: return@forEachIndexed
            if (base !in 39.0..401.0 || base % 1.0 != 0.0) return@forEachIndexed
            val blended = (base + glucose + trend * trendWeights[index]) / 2.0
            if (!blended.isFinite()) return@forEachIndexed
            val value = if (base < 70.0) min(base, blended) else blended
            points.put("m$minutes", value.coerceIn(39.0, 401.0))
        }
        if (points.length() == 0) return null
        return points.put("revision", REVISION).put("usedForDosing", false)
            .put("source", source).put("carbAgeMinutes", (at - carbsAt) / 60_000L)
    }

    private fun JSONObject.number(key: String) = (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() }

    class Snapshot(val origin: String, val source: String, val age: Int, val values: DoubleArray)

    // Export only recorded numeric points and fixed labels. Never fill gaps using later data.
    fun read(record: JSONObject): Snapshot? {
        if (record.optInt("revision", -1) != REVISION || record.opt("usedForDosing") != false) return null
        val age = record.optInt("carbAgeMinutes", -1).takeIf { it in 0..240 } ?: return null
        val source = record.optString("source").takeIf { it == "COB" || it == "UAM" } ?: return null
        val origin = if (record.optBoolean("replayed")) "REPLAY" else "RECORDED"
        val values = DoubleArray(horizons.size) { i ->
            record.number("m${horizons[i]}")?.takeIf { it in 39.0..401.0 } ?: Double.NaN
        }
        return Snapshot(origin, source, age, values)
    }
}
