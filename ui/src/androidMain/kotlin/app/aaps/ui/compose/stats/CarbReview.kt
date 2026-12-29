package app.aaps.ui.compose.stats

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.GV

private const val MINUTE = 60_000L
internal const val REVIEW_LENGTH = 96 * 60 * MINUTE
internal const val BOLUS_MARGIN = 30 * MINUTE
private const val WINDOW = 240 * MINUTE
internal data class ReviewPoint(val offsetMs: Long, val value: Double, val imported: Boolean)
internal data class LaterCarbs(val at: Long, val grams: Double, val durationMs: Long)

internal enum class MealTag { UNKNOWN, WITH_FOOD, WITHOUT_FOOD, LOW_TREATMENT }
internal enum class ReviewFilter { ALL, REPEAT, GAPS, WITH_FOOD, WITHOUT_FOOD, LOW_TREATMENT, UNKNOWN }

internal fun CarbEntry.matches(filter: ReviewFilter, tag: MealTag) = when (filter) {
    ReviewFilter.ALL -> true
    ReviewFilter.REPEAT -> previousMinutes != null
    ReviewFilter.GAPS -> gaps
    ReviewFilter.WITH_FOOD -> tag == MealTag.WITH_FOOD
    ReviewFilter.WITHOUT_FOOD -> tag == MealTag.WITHOUT_FOOD
    ReviewFilter.LOW_TREATMENT -> tag == MealTag.LOW_TREATMENT
    ReviewFilter.UNKNOWN -> tag == MealTag.UNKNOWN
}

/** A retrospective view of recorded events. No interpolation, delivery inference or profile adjustment. */
internal data class CarbEntry(
    val time: Long,
    val grams: Double,
    val extended: Boolean,
    val durationMs: Long,
    val laterExtended: List<LaterCarbs>,
    val overlaps: Boolean,
    val previousMinutes: Int?,
    val normalCount: Int,
    val smbCount: Int,
    val firstSmbAt: Long?,
    val firstHourSmbCount: Int,
    val glucose: List<Double?>,
    val incomplete: Boolean,
    val gaps: Boolean,
    val key: String?,
    val trace: List<ReviewPoint>,
    val importedHours: Set<Int>
) {
    val observedPeak get() = trace.maxByOrNull { it.value }
}

internal data class CarbReview(val asOf: Long, val events: List<CarbEntry>, val imported: Int)

internal fun carbReview(now: Long, carbs: List<CA>, boluses: List<BS>, readings: List<GV>): CarbReview {
    val start = now - REVIEW_LENGTH
    val entries = carbs.filter { it.isValid && it.amount.isFinite() && it.amount > 0 && it.timestamp in start..now }.sortedByDescending { it.timestamp }
    val insulin = boluses.filter { it.isValid && it.amount.isFinite() && it.amount > 0 && !it.isBasalInsulin && it.timestamp <= now }
    val cgm = readings.filter { it.isValid && it.value.isFinite() && it.value > 0 && it.timestamp <= now }
        .sortedBy { it.timestamp }
    val events = entries.mapIndexed { index, entry ->
        val t = entry.timestamp
        val end = minOf(t + WINDOW, now)
        val smb = insulin.filter { it.type == BS.Type.SMB && it.timestamp in t..end }
        // Show subsequent records separately. Their relationship to this meal is unknown.
        val later = entries.subList(0, index).asReversed().asSequence()
            .takeWhile { it.timestamp <= end }
            .filter { it.duration > 0 && it.timestamp > t }
            .map { LaterCarbs(it.timestamp, it.amount, it.duration) }.toList()
        val samples = cgm.filter { it.timestamp in (t - 5 * MINUTE)..end }
        val points = (0..4).map { hour ->
            val at = t + hour * 60 * MINUTE
            if (at > now) null
            else samples.lastOrNull { it.timestamp <= at }?.takeIf { at - it.timestamp <= 5 * MINUTE }
        }
        CarbEntry(
            time = t,
            grams = entry.amount,
            extended = entry.duration > 0,
            durationMs = entry.duration,
            laterExtended = later,
            overlaps = entries.getOrNull(index - 1)?.timestamp?.let { it <= end } == true,
            previousMinutes = entries.getOrNull(index + 1)?.let { t - it.timestamp }?.takeIf { it in 1..180 * MINUTE }?.let { (it / MINUTE).toInt() },
            normalCount = insulin.count { it.type == BS.Type.NORMAL && it.timestamp in (t - BOLUS_MARGIN)..(t + BOLUS_MARGIN) },
            smbCount = smb.size,
            firstSmbAt = smb.minOfOrNull { it.timestamp },
            firstHourSmbCount = smb.count { it.timestamp < t + 60 * MINUTE },
            glucose = points.map { it?.value },
            importedHours = points.indices.filter { hour -> points[hour]?.let { HistoryArchive.isRecovered(it) } == true }.toSet(),
            key = reviewKey(entry),
            trace = samples.filter { it.timestamp >= t }.map { ReviewPoint(it.timestamp - t, it.value, HistoryArchive.isRecovered(it)) },
            incomplete = end < t + WINDOW,
            gaps = samples.isEmpty() || points.first() == null ||
                end - samples.last().timestamp > 5 * MINUTE ||
                samples.zipWithNext().any { (a, b) -> b.timestamp - a.timestamp > 5 * MINUTE }
        )
    }
    return CarbReview(now, events, cgm.count { it.timestamp >= start && HistoryArchive.isRecovered(it) })
}
