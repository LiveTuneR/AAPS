package app.aaps

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.smoothing.NoSmoothingPlugin
import app.aaps.plugins.smoothing.UnscentedKalmanFilterPlugin
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class LumiMinuteObservationTest {
    private val t = 1_800_000_000_000L
    private val logger = mock<AAPSLogger>(stubOnly = true)
    private val clock = mock<DateUtil>()
    private fun row(at: Long, value: Double = 120.0) =
        GV(timestamp = at, value = value, raw = null, noise = null, sourceSensor = SourceSensor.AIDEX, trendArrow = TrendArrow.FLAT)

    @Test fun followsEveryCommittedMinuteWithIndependentFilterState() {
        val real = mock<Preferences>()
        val active = mock<UnscentedKalmanFilterPlugin>()
        val history = (1..80).map { row(t - it * 60_000L) }.toMutableList()
        val monitor = LumiMinuteObservation(logger, clock) {
            UnscentedKalmanFilterPlugin(logger, mock(), ObservationPreferences(real), mock(), mock())
        }
        repeat(31) { i ->
            val current = row(t + i * 60_000L, 120.0 - i)
            whenever(clock.now()).thenReturn(current.timestamp + 12_500L)
            val snapshot = history.map { it.copy() }
            val result = monitor.sample(current, listOf(current), history, active, true)
            assertEquals("LUMI_MINUTE", result.getString("stage"))
            assertEquals(current.timestamp, result.getLong("rawBgTimestamp"))
            assertFalse(result.getBoolean("usedForDosing"))
            if (i > 12) assertTrue(result.getDouble("delta") < 0)
            assertEquals(snapshot, history)
            assertEquals("NO_NEW_HEAD", monitor.sample(current, listOf(current), history, active, true).getString("reason"))
            history.add(0, current)
        }
        verifyNoInteractions(real, active)
    }

    @Test fun noObservationOnRepairsAloneFutureReadingsOrActiveCalibration() {
        val filter = NoSmoothingPlugin(logger, mock(), mock())
        val monitor = LumiMinuteObservation(logger, clock) { error("UKF not selected") }
        val head = row(t)
        val rows = (1..20).map { row(t - it * 60_000L) }
        whenever(clock.now()).thenReturn(t + 1000)
        assertEquals("NO_NEW_HEAD", monitor.sample(head, rows, rows, filter, true).getString("reason"))
        val future = row(t + 60_000)
        assertEquals("NO_NEW_HEAD", monitor.sample(future, listOf(future), rows, filter, true).getString("reason"))
        assertEquals("CALIBRATION", monitor.sample(head, listOf(head), rows, filter, false).getString("reason"))
    }

    @Test fun oneHeadPerMergedBatchAndFiveMinuteUnits() {
        val filter = NoSmoothingPlugin(logger, mock(), mock())
        whenever(clock.now()).thenReturn(t + 12_000)
        val monitor = LumiMinuteObservation(logger, clock) { error("UKF not selected") }
        val rows = (0..20).map { row(t - it * 60_000L, 120.0 + it) }
        val result = monitor.sample(rows.first(), rows.take(7), rows.drop(7), filter, true)
        assertEquals("LUMI_MINUTE", result.getString("stage"))
        assertEquals(6, result.getInt("historyCount"))
        assertEquals(-5.0, result.getDouble("delta"))
        assertFalse(result.getBoolean("usedForDosing"))
    }
}
