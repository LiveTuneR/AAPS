package app.aaps.ui.compose.stats

import app.aaps.core.data.model.GV
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil

internal data class DailyCoverage(val day: LocalDate, val observed: Int, val possible: Int, val imported: Int)
internal data class ProfileBand(val lower: Double, val middle: Double, val upper: Double, val days: Int, val imported: Int)
internal data class DailyProfile(val coverage: List<DailyCoverage>, val intervals: Map<Int, List<ProfileBand?>>)

/** Nearest rank uses observed values only. Daily medians give each represented date equal weight. */
private fun List<Double>.percentile(percent: Int) = this[ceil(size * percent / 100.0).toInt() - 1]

internal fun dailyProfile(today: LocalDate, zone: ZoneId, readings: List<GV>): DailyProfile {
    val dates = (14 downTo 1).map { today.minusDays(it.toLong()) }
    val start = dates.first().atStartOfDay(zone).toInstant().toEpochMilli()
    val end = today.atStartOfDay(zone).toInstant().toEpochMilli()
    val byDate = readings.asSequence()
        .filter { it.isValid && it.value.isFinite() && it.value > 0 && it.timestamp in start until end }
        .distinctBy { it.timestamp }
        .map { Instant.ofEpochMilli(it.timestamp).atZone(zone) to it }
        .groupBy { it.first.toLocalDate() }
    // Count elapsed five-minute slots, including 23/25-hour days. Wall-clock intervals
    // are intentionally grouped together when clocks move back.
    val coverage = dates.map { day ->
        val midnight = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val next = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val filled = byDate[day].orEmpty().map { (it.first.toInstant().toEpochMilli() - midnight) / 300_000L }.toSet()
        DailyCoverage(day, filled.size, ((next - midnight) / 300_000L).toInt(),
            byDate[day].orEmpty().count { HistoryArchive.isRecovered(it.second) })
    }
    val intervals = listOf(15, 30, 60).associateWith { step ->
        val slots = List(1440 / step) { mutableListOf<Double>() }
        val imported = IntArray(slots.size)
        byDate.values.forEach { samples ->
            samples.groupBy { (it.first.hour * 60 + it.first.minute) / step }.forEach { (slot, rows) ->
                slots[slot].add(rows.map { it.second.value }.sorted().percentile(50))
                imported[slot] += rows.count { HistoryArchive.isRecovered(it.second) }
            }
        }
        slots.mapIndexed { index, unsorted ->
            val values = unsorted.sorted()
            if (values.isEmpty()) null
            else ProfileBand(values.percentile(25), values.percentile(50), values.percentile(75), values.size, imported[index])
        }
    }
    return DailyProfile(coverage, intervals)
}
