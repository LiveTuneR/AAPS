package app.aaps.ui.compose.overview

import app.aaps.core.interfaces.overview.graph.BgDataPoint
import app.aaps.core.interfaces.overview.graph.BgType
import app.aaps.core.interfaces.overview.graph.GraphDataPoint
import kotlinx.coroutines.flow.StateFlow

/** Display labels from the selected plugins. These do not identify the sender of an individual sample. */
data class OverviewSources(
    val glucose: String? = null,
    val glucoseWarning: String? = null,
    val pump: String? = null,
    val pumpDataTime: StateFlow<Long>? = null,
    val algorithm: String? = null,
    val info: ApexOverviewInfo = ApexOverviewInfo()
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
internal fun overviewEvidence(readings: List<BgDataPoint>, buckets: List<BgDataPoint>, now: Long) =
    OverviewTimeline(readings, buckets).at(now)

/** Reuse the sorted readings between clock ticks. Time bounds are recalculated on every tick. */
internal class OverviewTimeline(readings: List<BgDataPoint>, buckets: List<BgDataPoint>) {
    private fun valid(point: BgDataPoint) = point.timestamp > 0 && point.value.isFinite() && point.value > 0
    private val regular = readings.filter { it.type == BgType.REGULAR && !it.filledGap && valid(it) }.sortedBy { it.timestamp }
    private val grid = buckets.filter { it.type == BgType.BUCKETED && valid(it) }.sortedByDescending { it.timestamp }

    fun at(now: Long): OverviewEvidence {
        val start = now - 24 * HOUR_MS
        val hours = MutableList(24) { false }
        var latest: BgDataPoint? = null
        var conflicting = false
        var longest: ReadingInterval? = null
        var count = 0
        for (point in regular) {
            val time = point.timestamp
            if (time <= start) continue
            if (time > now) break
            val last = latest
            if (last != null && time == last.timestamp) {
                if (point.value != last.value) conflicting = true
                latest = point
                continue
            }
            conflicting = false
            count++
            hours[((time - start - 1) / HOUR_MS).toInt()] = true
            val old = longest
            if (last != null && (old == null || time - last.timestamp > old.end - old.start))
                longest = ReadingInterval(last.timestamp, time)
            latest = point
        }
        return OverviewEvidence(count, hours, longest, latest.takeUnless { conflicting }, conflicting,
            grid.firstOrNull { it.timestamp > start && it.timestamp <= now })
    }
}

internal data class SensorTiming(val reading: Long, val input: Long, val calculated: Long) {
    val newerThanCalculation get() = reading > calculated
}

// These are measurement timestamps. They cannot establish when a delayed sample reached the phone.
internal fun OverviewEvidence.sensorTiming(input: Long, calculated: Long, now: Long): SensorTiming? {
    val reading = lastReading?.timestamp ?: return null
    if (conflictingLatest || input !in 1..calculated || calculated > now || reading !in 1..now ||
        now - input > 420_000L || now - reading > 420_000L) return null
    return SensorTiming(reading, input, calculated)
}

/** A basal graph is a step series. Show its value only inside the covered time range. */
internal fun overviewRateAt(steps: List<GraphDataPoint>, at: Long): Double? {
    if (at <= 0 || steps.none { it.timestamp >= at }) return null
    return steps.lastOrNull { it.timestamp in 1..at }?.value?.takeIf { it.isFinite() && it >= 0.0 }
}
