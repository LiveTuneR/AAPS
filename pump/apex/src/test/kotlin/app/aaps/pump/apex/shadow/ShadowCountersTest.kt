package app.aaps.pump.apex.shadow

import app.aaps.pump.apex.connectivity.commands.device.GetValue
import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import app.aaps.pump.apex.connectivity.commands.pump.PumpObject
import app.aaps.pump.apex.utils.keys.ApexBooleanKey
import com.google.common.truth.Truth.assertThat
import org.joda.time.DateTimeZone
import org.joda.time.LocalDate
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

internal fun shadowWire(
    index: Int = 0, count: Int = 1, steps: Steps = Steps(400, 20, 40),
    day: Int = 26 - index, month: Int = 12, year: Int = 26
): PumpCommand {
    fun le(n: Int) = byteArrayOf(n.toByte(), (n shr 8).toByte())
    val data = byteArrayOf(0xaa.toByte(), 18, count.toByte(), 0xa3.toByte(), 0x26, index.toByte(),
        *le(steps.bolus), *le(steps.scheduled), *le(steps.temporary), year.toByte(), month.toByte(), day.toByte(), 0, 0, 0)
    return PumpCommand(data).also { it.calculatedChecksum().copyInto(data, 16) }
}

class ShadowCountersTest {
    private val t = 1_793_836_800_000L
    private val dt = 300_000L
    private fun day(bolus: Int, basal: Int, temp: Int, n: Int = 0) =
        ShadowDay(LocalDate(t, DateTimeZone.UTC).plusDays(n), Steps(basal, temp, bolus))
    private val mark = ShadowMark(t, day(40, 400, 20))

    @Test fun dedicatedObjectCannotBecomeTddImportAndMustBeEnabledLocally() {
        val query = GetValue(mock(), GetValue.Value.ShadowDays)
        assertThat(query.type).isEqualTo(0x35)
        assertThat(query.valueId).isEqualTo(0x26)
        assertThat(query.paddingValue).isEqualTo(1)
        assertThat(query.isWrite).isFalse()
        assertThat(PumpObject.fromDeviceCommand(query)).isEqualTo(PumpObject.ShadowDay)
        assertThat(PumpObject.fromDeviceCommand(GetValue(mock(), GetValue.Value.TDDs))).isEqualTo(PumpObject.TDDEntry)
        assertThat(ApexBooleanKey.ShadowV4.defaultValue).isFalse()
        assertThat(ApexBooleanKey.ShadowV4.exportable).isFalse()
        assertThat(shadowWire().verify()).isTrue()
    }

    @Test fun parsesUnsignedCountersAndOrdersTenLatestEvenWhenMoreAreDeclared() {
        val steps = Steps(32882, 500, 1010)
        val frames = (9 downTo 0).map { ShadowFrame(shadowWire(it, 31, steps)) }
        val days = ShadowFrame.days(frames)!!
        assertThat(days.size).isEqualTo(10)
        assertThat(days.first()).isEqualTo(ShadowDay(LocalDate(2026, 12, 26), steps))
        assertThat(days.last().date).isEqualTo(LocalDate(2026, 12, 17))
        assertThat(ShadowFrame.days(frames.drop(1))).isNull()
    }

    @Test fun partialDuplicateConflictingReversedInvalidAndUndatedHeadAreRejected() {
        val a = ShadowFrame(shadowWire(0, 2))
        val b = ShadowFrame(shadowWire(1, 2))
        for (batch in listOf(
            emptyList(), listOf(a), listOf(a, a), listOf(a, ShadowFrame(shadowWire(1, 3))),
            listOf(a, ShadowFrame(shadowWire(1, 2, day = 27))), listOf(b, ShadowFrame(shadowWire(0, 2, day = 31, month = 2))),
            listOf(ShadowFrame(shadowWire(day = 0, month = 0, year = 0))),
            listOf(ShadowFrame(shadowWire(steps = Steps(65535, 40, 0))))
        )) assertThat(ShadowFrame.days(batch)).isNull()
        assertThat(ShadowFrame.days(listOf(a, ShadowFrame(shadowWire(1, 2, day = 0, month = 0, year = 0))))!![1].date).isNull()
    }

    @Test fun sameCounterInputsAsTheV4Reference() {
        for ((key, record, expect) in listOf(
            Triple("steady", day(40, 403, 20), 3),
            Triple("bolus", day(60, 403, 20), 3),
            Triple("temporary", day(60, 400, 25), 5),
            Triple("mixed", day(60, 401, 22), 3),
            Triple("stopped", day(40, 400, 20), 0)
        )) {
            val result = counterStep(mark, t + dt, listOf(record)) as CounterStep.Close
            assertThat(result.moved.basal).isEqualTo(expect)
            assertThat(result.moved.bolus).isEqualTo(record.steps.bolus - 40)
            println("SHADOWCHECK $key " + result.moved.basal)
        }
        val previous = ShadowMark(t - dt, day(40, 400, 20, -1))
        val days = listOf(day(0, 1, 0), day(40, 403, 20, -1))
        val before = counterStep(previous, t, days) as CounterStep.Close
        val after = counterStep(before.next, t + dt, listOf(day(0, 4, 0))) as CounterStep.Close
        assertThat(before.moved.basal).isEqualTo(3)
        assertThat(after.moved.basal).isEqualTo(4)
        println("SHADOWCHECK midnight " + before.moved.basal + " " + after.moved.basal)
        assertThat(counterStep(mark, t, days)).isEqualTo(CounterStep.Wait)
        assertThat(counterStep(mark, t + dt, null)).isEqualTo(CounterStep.Postpone)
        assertThat(counterStep(previous, t, days.take(1))).isEqualTo(CounterStep.Restart)
        println("SHADOWCHECK same_time WAIT")
        println("SHADOWCHECK damaged POSTPONE")
        println("SHADOWCHECK missing_previous_day RESTART")
    }

    @Test fun aPowerCutCanLeaveTheKeptCountersInAnUndatedCell() {
        val reset = day(0, 2, 1)
        val cut = ShadowDay(null, Steps(402, 21, 40))
        val step = counterStep(mark, t + dt, listOf(reset, cut)) as CounterStep.Close
        assertThat(step.moved).isEqualTo(Steps(4, 2, 0))
        assertThat(step.next.day).isEqualTo(reset)
        assertThat(counterStep(mark, t + dt, listOf(reset))).isEqualTo(CounterStep.Restart)
        assertThat(counterStep(mark, t + dt, listOf(day(39, 405, 20)))).isEqualTo(CounterStep.Restart)
    }

    @Test fun copiedRowsAtMidnightDoNotMultiplyTheNewDay() {
        val next = day(1, 4, 1, 1)
        val step = counterStep(mark, t + dt, listOf(next, next, day(40, 403, 20))) as CounterStep.Close
        assertThat(step.moved).isEqualTo(Steps(3, 0, 0))
        assertThat(step.next.day.steps.total).isEqualTo(0)
    }
}
