package app.aaps.ui.compose.overview

import app.aaps.core.interfaces.overview.graph.BgDataPoint
import app.aaps.core.interfaces.overview.graph.BgType
import app.aaps.core.interfaces.overview.graph.GraphDataPoint
import app.aaps.core.interfaces.pump.PumpDiagnostics
import kotlinx.coroutines.flow.StateFlow

/** Display labels from the selected plugins. These do not identify the sender of an individual sample. */
data class OverviewSources(
    val glucose: String? = null,
    val glucoseWarning: String? = null,
    val pump: String? = null,
    val pumpDataTime: StateFlow<Long>? = null,
    val algorithm: String? = null,
    val pumpDiagnostics: PumpDiagnostics? = null
)

internal data class ReadingInterval(val start: Long, val end: Long)

internal data class OverviewEvidence(
    val timestamps: Int,
    val hours: List<Boolean>,
    val longest: ReadingInterval?,
    val lastReading: BgDataPoint?,
    val conflictingLatest: Boolean,
    val lastBucket: BgDataPoint?
)

private const val HOUR_MS = 3_600_000L

/** Only observed graph points contribute to the timeline. No expected sampling rate is assumed. */
internal fun overviewEvidence(readings: List<BgDataPoint>, buckets: List<BgDataPoint>, now: Long): OverviewEvidence {
    val start = now - 24 * HOUR_MS
    fun eligible(point: BgDataPoint) =
        point.timestamp > 0 && point.timestamp > start && point.timestamp <= now && point.value.isFinite() && point.value > 0

    val actual = readings.filter { it.type == BgType.REGULAR && !it.filledGap && eligible(it) }.sortedBy { it.timestamp }
    val hours = MutableList(24) { false }
    var previous: Long? = null
    var longest: ReadingInterval? = null
    var count = 0
    for (point in actual) {
        val time = point.timestamp
        val last = previous
        if (time == last) continue
        count++
        // Closed on the right, like the complete (start, now] window.
        hours[((time - start - 1) / HOUR_MS).toInt()] = true
        val old = longest
        if (last != null && (old == null || time - last > old.end - old.start)) longest = ReadingInterval(last, time)
        previous = time
    }
    val latest = actual.lastOrNull()
    val conflicting = latest != null && actual.any { it.timestamp == latest.timestamp && it.value != latest.value }
    val grid = buckets.filter { it.type == BgType.BUCKETED && eligible(it) }.maxByOrNull { it.timestamp }
    return OverviewEvidence(count, hours, longest, latest.takeUnless { conflicting }, conflicting, grid)
}

/** A basal graph is a step series. Show its value only inside the covered time range. */
internal fun overviewRateAt(steps: List<GraphDataPoint>, at: Long): Double? {
    if (at <= 0 || steps.none { it.timestamp >= at }) return null
    return steps.lastOrNull { it.timestamp in 1..at }?.value?.takeIf { it.isFinite() && it >= 0.0 }
}
