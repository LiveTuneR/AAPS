package app.aaps.ui.compose.overview

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.aps.SmbObservation
import app.aaps.core.interfaces.overview.graph.BgDataPoint
import app.aaps.core.interfaces.overview.graph.BgType

private const val MINUTE = 60_000L

enum class SmbDisplayReason {
    NOT_ELIGIBLE, LOW_FORECAST, LARGE_CHANGE, IOB_LIMIT, WAIT, BELOW_STEP, NO_ADDITIONAL_NEED, NO_REQUEST,
    REQUEST_ONLY, HELD, PROCESSED, ADJUSTED
}

/** The list stores only points calculated for this run. Nothing is extrapolated from the final point. */
data class ForecastRow(val m15: Int?, val m30: Int?, val m60: Int?)

data class ForecastReview(
    val calculatedAt: Long,
    val sampleAt: Long,
    val inputMgdl: Double,
    val minimumMgdl: Double,
    val guardMgdl: Double,
    val eventualMgdl: Double?,
    val cob: ForecastRow?,
    val uam: ForecastRow?,
    val iob: ForecastRow?,
    val requested: Double,
    val processed: Double?,
    val reason: SmbDisplayReason,
    val iobLimited: Boolean,
    val atSizeLimit: Boolean
)

internal fun smbDisplayReason(
    facts: SmbObservation, requested: Double, processed: Double?, requirement: Double? = null
): SmbDisplayReason = when {
    requested > 0 && processed == null -> SmbDisplayReason.REQUEST_ONLY
    requested > 0 && processed == 0.0 -> SmbDisplayReason.HELD
    requested > 0 && processed != requested -> SmbDisplayReason.ADJUSTED
    requested > 0 -> SmbDisplayReason.PROCESSED
    facts.excessiveDelta -> SmbDisplayReason.LARGE_CHANGE
    facts.preventedByForecast -> SmbDisplayReason.LOW_FORECAST
    facts.iobBlocked -> SmbDisplayReason.IOB_LIMIT
    !facts.eligibleAtStart -> SmbDisplayReason.NOT_ELIGIBLE
    requirement != null && requirement.isFinite() && requirement <= 0.0 ->
        if (facts.iobLimited) SmbDisplayReason.IOB_LIMIT else SmbDisplayReason.NO_ADDITIONAL_NEED
    facts.belowStep -> SmbDisplayReason.BELOW_STEP
    facts.intervalWaiting -> SmbDisplayReason.WAIT
    else -> SmbDisplayReason.NO_REQUEST
}

private fun List<Int>?.nearby(): ForecastRow? {
    if (this == null) return null
    fun point(n: Int) = getOrNull(n)?.takeIf { it in 39..401 }
    return ForecastRow(point(3), point(6), point(12)).takeIf { it.m15 != null || it.m30 != null || it.m60 != null }
}

/** Only an actual local SMB result can supply the two different minimums. */
internal fun forecastReview(
    result: APSResult, raw: RT, at: Long, now: Long, requested: Double?, processed: Double?
): ForecastReview? {
    val facts = raw.smbObservation ?: return null
    if (result.algorithm != APSResult.Algorithm.SMB || result.stoppedEarly || result.date != at ||
        requested == null || !requested.isFinite() || requested < 0 || processed?.let { !it.isFinite() || it < 0 } == true
    ) return null
    val input = result.glucoseStatus ?: return null
    val predictions = raw.predBGs ?: return null
    if (input.date !in 1..at || at > now || now - input.date > 7 * MINUTE) return null
    if (listOf(input.glucose, facts.minimumMgdl, facts.guardMgdl).any { !it.isFinite() || it <= 0.0 || it >= 999.0 }) return null
    return ForecastReview(
        at, input.date, input.glucose, facts.minimumMgdl, facts.guardMgdl,
        raw.eventualBG?.takeIf { it.isFinite() && it > 0 && it < 999 },
        predictions.COB.nearby(), predictions.UAM.nearby(), predictions.IOB.nearby(),
        requested, processed,
        smbDisplayReason(facts, requested, processed, raw.insulinReq), facts.iobLimited, facts.atSizeLimit && requested > 0
    )
}

/** Observation only. Strictly consecutive one-minute samples, with no interpolation or duplicate counting.
 * Values are already in the graph's display units. A rise is not classified as food.
 */
internal fun observedRise(points: List<BgDataPoint>, units: GlucoseUnit, latest: Long, now: Long): Double? {
    if (latest !in 1..now || now - latest >= 2 * MINUTE) return null
    val values = DoubleArray(11) { Double.NaN }
    for (p in points) {
        if (p.type != BgType.REGULAR || p.timestamp < latest - 10 * MINUTE) continue
        val age = latest - p.timestamp
        if (age < 0 || age % MINUTE != 0L || p.filledGap || p.value <= 0 || !p.value.isFinite()) return null
        val j = (age / MINUTE).toInt()
        if (!values[j].isNaN()) return null
        values[j] = p.value
    }
    if (values.any { it.isNaN() } || values[0] <= values[5] || values[5] <= values[10]) return null
    val change = values[0] - values[10]
    // Both displays must classify the very same 18 mg/dL change, including the boundary.
    val mgdl = if (units == GlucoseUnit.MGDL) change else change * Constants.MMOLL_TO_MGDL
    return change.takeIf { mgdl + 1e-9 >= 18.0 }
}
