package app.aaps.wear.complications

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ComplicationDemandTest {

    @Test fun `idle watch needs no polling and a request wakes only its picture`() = runTest {
        var clockReads = 0
        val now = { clockReads++; 100L + testScheduler.currentTime }
        val custom = ComplicationDemand(now)
        val circle = ComplicationDemand(now)
        var starts = 0
        custom.onResume = { starts++ }
        val waiting = async { circle.awaitActive() }
        runCurrent()
        val before = clockReads
        advanceTimeBy(3_600_000L)
        runCurrent()
        assertThat(clockReads - before).isEqualTo(0)
        assertThat(starts).isEqualTo(0)
        assertThat(waiting.isCompleted).isFalse()
        custom.requested()
        runCurrent()
        assertThat(starts).isEqualTo(1)
        assertThat(waiting.isCompleted).isFalse()
        circle.requested()
        runCurrent()
        assertThat(waiting.isCompleted).isTrue()
        assertThat(waiting.await()).isEqualTo(3_600_100L)
        assertThat(starts).isEqualTo(1)
    }

    @Test fun `a request before subscription survives and ambient waits for a new frame`() = runTest {
        val demand = ComplicationDemand { 1_000L + testScheduler.currentTime }
        demand.requested()
        val first = demand.awaitActive()
        val second = async { demand.awaitActive(after = first) }
        runCurrent()
        assertThat(second.isCompleted).isFalse()
        demand.clear()
        advanceTimeBy(30_000L)
        runCurrent()
        assertThat(second.isCompleted).isFalse()
        demand.requested()
        assertThat(second.await()).isEqualTo(31_000L)
    }

    @Test fun `only the first request after a gap or slot removal restarts the custom face`() {
        var now = 1_000L
        val demand = ComplicationDemand { now }
        var starts = 0
        demand.onResume = { starts++ }
        repeat(5) {
            demand.requested()
            now += 1_000L
        }
        assertThat(starts).isEqualTo(1)
        now += 600_000L
        assertThat(demand.active).isFalse()
        demand.requested()
        assertThat(starts).isEqualTo(2)
        demand.clear()
        assertThat(demand.active).isFalse()
        demand.requested()
        assertThat(starts).isEqualTo(3)
        now -= 60_000L
        assertThat(demand.active).isFalse()
        // Use a realistic positive wall time after the adjustment.
        demand.requested()
        assertThat(starts).isEqualTo(4)
        assertThat(demand.active).isTrue()
    }

    @Test fun `a stale request must not keep the updater spinning until a real one arrives`() = runTest {
        val demand = ComplicationDemand { 1_000L + testScheduler.currentTime }
        demand.requested()
        advanceTimeBy(600_000L)
        val waiting = async { demand.awaitActive() }
        runCurrent()
        assertThat(waiting.isCompleted).isFalse()
        demand.requested()
        runCurrent()
        assertThat(waiting.await()).isEqualTo(601_000L)
    }
}
