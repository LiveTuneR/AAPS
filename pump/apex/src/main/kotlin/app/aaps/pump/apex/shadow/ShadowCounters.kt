package app.aaps.pump.apex.shadow

import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import app.aaps.pump.apex.connectivity.commands.pump.PumpObject
import app.aaps.pump.apex.connectivity.commands.pump.PumpObjectModel
import app.aaps.pump.apex.utils.getUnsignedShort
import org.joda.time.LocalDate

// Adapted from the AGPL-3.0 Apex driver v4 2026.12.25.1, russoturisto2026-create/aaps-apex-driver,
// protocol/ApexDailyRecord.kt, statistics/StatisticsDays.kt and basal/BasalPeriod.kt.
// Keep integer motor steps until the comparison with the AAPS profile. No pump history writes.
internal data class Steps(val scheduled: Int, val temporary: Int, val bolus: Int) {
    val basal get() = scheduled + temporary
    val total get() = basal + bolus
    fun holds(old: Steps) = scheduled >= old.scheduled && temporary >= old.temporary && bolus >= old.bolus
    operator fun plus(other: Steps) = Steps(scheduled + other.scheduled, temporary + other.temporary, bolus + other.bolus)
    operator fun minus(other: Steps) = Steps(scheduled - other.scheduled, temporary - other.temporary, bolus - other.bolus)
}

internal data class ShadowDay(val date: LocalDate?, val steps: Steps)

internal class ShadowFrame(command: PumpCommand) : PumpObjectModel(PumpObject.ShadowDay) {
    val count = command.recordCount
    private val bytes = command.objectData
    private fun byte(at: Int) = bytes[at].toInt() and 255
    val index = if (bytes.size > 1) byte(1) else -1

    override fun validate(): String? =
        if (bytes.size == 12 && byte(0) == 0x26 && index in 0 until minOf(count, BURST)) null
        else "Invalid daily statistics slot"

    // Protocols 4.11/12 use plain digits. An undated closed day may follow a power loss.
    private fun day(): ShadowDay? {
        val date = when {
            byte(8) == 0 && byte(9) == 0 && byte(10) == 0 -> null
            byte(8) > 99 -> return null
            else -> try {
                LocalDate(2000 + byte(8), byte(9), byte(10))
            } catch (_: IllegalArgumentException) {
                return null
            }
        }
        val steps = Steps(getUnsignedShort(bytes, 4), getUnsignedShort(bytes, 6), getUnsignedShort(bytes, 2))
        if (steps.total > 65535) return null
        return ShadowDay(date, steps)
    }

    companion object {
        private const val BURST = 10

        fun days(reply: List<PumpObjectModel>?): List<ShadowDay>? {
            val frames = reply?.filterIsInstance<ShadowFrame>() ?: return null
            val count = frames.firstOrNull()?.count ?: return null
            if (frames.size != reply.size || frames.size != minOf(count, BURST)) return null
            val days = frames.sortedBy { it.index }.mapIndexed { i, frame ->
                if (frame.count != count || frame.index != i || frame.validate() != null) return null
                frame.day() ?: return null
            }
            if (days.first().date == null) return null
            if (days.mapNotNull { it.date }.zipWithNext().any { (new, old) -> old > new }) return null
            return days
        }
    }
}

internal data class ShadowMark(val at: Long, val day: ShadowDay)

internal sealed interface CounterStep {
    data object Wait : CounterStep
    data object Postpone : CounterStep
    data object Restart : CounterStep
    data class Close(val moved: Steps, val next: ShadowMark, val midnight: Boolean) : CounterStep
}

/** The two basal fields are disjoint. Never derive basal by subtracting an AAPS bolus from TDD. */
internal fun counterStep(start: ShadowMark, at: Long, days: List<ShadowDay>?): CounterStep {
    if (at <= start.at) return CounterStep.Wait
    val top = days?.firstOrNull() ?: return CounterStep.Postpone
    if (top.date == null || start.day.date == null) return CounterStep.Postpone
    val old = start.day
    var i = days.indexOfFirst { it.date == old.date }
    if (i < 0) return CounterStep.Restart
    if (!days[i].steps.holds(old.steps)) {
        // After power loss the original counters can survive directly below the new day.
        val cut = days.getOrNull(++i) ?: return CounterStep.Restart
        if (cut.date != null || !cut.steps.holds(old.steps)) return CounterStep.Restart
    }
    val midnight = i > 0 && top.date != old.date
    var moved = days[i].steps - old.steps
    for (j in 0 until i) {
        if (j == 0 && midnight) continue
        val day = days[j]
        val above = days.getOrNull(j - 1)
        if (day.date != null && above?.date == day.date && above.steps.holds(day.steps)) continue
        moved += day.steps
    }
    // V4 keeps all steps of the new day for the following interval, even if read after 00:00.
    val next = if (midnight) top.copy(steps = Steps(0, 0, 0)) else top
    return CounterStep.Close(moved, ShadowMark(at, next), midnight)
}
