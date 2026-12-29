package app.aaps.ui.compose.overview

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

internal class ActivityWindowTest {
    private val t = 50_000_000L
    private val steps = ActivityRow("s", t - 120_000L, t - 60_000L, steps = 80)
    private val pulse = ActivityRow("p", t - 40_000L, t, pulse = listOf(t - 400L to 75L, t + 200L to 110L))

    @Test fun noWorkoutIndependentChannelsCorrectionAndDeletion() {
        val history = ActivityHistory()
        assertEquals(80L, history.update(t, listOf("s" to steps, "s" to steps)).steps)
        val both = history.update(t, listOf("s" to steps.copy(steps = 70), "p" to pulse))
        assertEquals(70L, both.steps)
        assertEquals(75L, both.bpm)
        assertEquals(t - 400L, both.heartAt)
        val heartOnly = history.update(t, listOf("s" to null))
        assertNull(heartOnly.steps)
        assertEquals(75L, heartOnly.bpm)
        assertNull(history.update(t, listOf("p" to null)).latest)
    }

    @Test fun overlappingAndLateRowsAreNotAddedOrMadeCurrent() {
        val history = ActivityHistory()
        val second = steps.copy(id = "s2", start = steps.start + 1)
        val result = history.update(t, listOf("s" to steps, "s2" to second, "p" to pulse))
        assertTrue(result.overlap)
        assertNull(result.steps)
        assertEquals(75L, result.bpm)
        assertEquals(80L, history.update(t, listOf("s2" to null)).steps)
        val later = history.update(t + ActivityHistory.WINDOW, listOf("s" to steps))
        assertNull(later.latest)
        assertNull(later.bpm)
        assertNull(later.steps)
    }

    @Test fun futureDataAndPartialIntervalsCannotBecomeEvidence() {
        val history = ActivityHistory()
        assertNull(history.update(t, listOf("s" to steps.copy(start = t - ActivityHistory.WINDOW - 1))).steps)
        assertNull(history.update(t, listOf("p" to pulse.copy(end = t + 1))).bpm)
        assertNull(history.update(t, listOf("s" to steps.copy(steps = -1))).latest)
    }

    @Test fun noOverlapNoCatchUpAndNoBurstOnRepeatedTicks() {
        val gate = ActivityReadGate()
        val reads = (0L until 1440L).count { minute ->
            val start = gate.begin(minute * 60_000L)
            if (start) {
                assertFalse(gate.begin(minute * 60_000L + 500_000L))
                gate.finish()
            }
            start
        }
        assertEquals(288, reads)
        assertTrue(gate.begin(500_000_000L))
        gate.finish()
        assertFalse(gate.begin(500_000_001L))
        gate.reset()
        assertTrue(gate.begin(500_000_002L))
    }
}
