package app.aaps.pump.apex

import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import app.aaps.pump.apex.connectivity.commands.pump.TDDEntry
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

/** The external v4 BasalPeriod.step test uses these same synthetic daily counters.
 * This reader is test-only. It does not modify temporary basal rows or insulin on board. */
class ApexDeliveryComparisonTest {
    private fun day(bolus: Int, basal: Int, temporary: Int, day: Int = 8): TDDEntry {
        val frame = byteArrayOf(0xaa.toByte(), 17, 1, 0xa3.toByte(), 6, 0,
            bolus.toByte(), (bolus shr 8).toByte(), basal.toByte(), (basal shr 8).toByte(),
            temporary.toByte(), (temporary shr 8).toByte(), 26, 11, day.toByte(), 0, 0)
        val packet = PumpCommand(frame)
        packet.calculatedChecksum().copyInto(frame, 15)
        assertThat(packet.verify()).isTrue()
        return TDDEntry(packet, mock())
    }

    private fun basalSteps(d: TDDEntry) = d.basal + d.temporaryBasal

    @Test fun dailyCounterFixtures() {
        val previous = day(40,400,20)
        for ((key, record, expected) in listOf(
            Triple("steady", day(40,403,20), 3),
            Triple("bolus", day(60,403,20), 3),
            Triple("temporary", day(60,400,25), 5),
            Triple("mixed", day(60,401,22), 3),
            Triple("stopped", day(40,400,20), 0)
        )) {
            val steps = basalSteps(record) - basalSteps(previous)
            assertThat(steps).isEqualTo(expected)
            assertThat(record.total - previous.total).isEqualTo(steps + record.bolus - previous.bolus)
            println("A9CHECK $key $steps")
        }
        val finished = basalSteps(day(40,403,20,7)) - basalSteps(day(40,400,20,7))
        val early = day(0,1,0)
        val after = basalSteps(day(0,4,0))
        assertThat(finished).isEqualTo(3)
        assertThat(basalSteps(early)).isEqualTo(1)
        assertThat(after).isEqualTo(4)
        println("A9CHECK midnight $finished $after")
    }
}
