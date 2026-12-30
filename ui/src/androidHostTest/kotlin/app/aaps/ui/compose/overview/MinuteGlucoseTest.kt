package app.aaps.ui.compose.overview

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.interfaces.overview.graph.MinuteGlucose
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class MinuteGlucoseTest {
    private val t = 1_800_000_000_000L
    private val grid = InMemoryGlucoseValue(timestamp = t, value = 220.0, smoothed = 221.0,
        trendArrow = TrendArrow.FLAT, sourceSensor = SourceSensor.AIDEX)
    private val next = GV(timestamp = t + 180_000L, value = 210.0, raw = null, noise = null,
        trendArrow = TrendArrow.SINGLE_DOWN, sourceSensor = SourceSensor.AIDEX)

    @Test fun fallingMinuteIsVisibleEvenWhenTheLoopGridIsStillFlat() {
        val prior = grid.copy()
        repeat(5) { minute ->
            val time = t + minute * 60_000
            val row = next.copy(timestamp = time, value = 220.0 - minute)
            val shown = MinuteGlucose.select(grid, row, time + 12_000)
            assertThat(shown).isEqualTo(row)
            assertThat(shown!!.timestamp).isEqualTo(time)
            assertThat(shown.trendArrow).isEqualTo(TrendArrow.SINGLE_DOWN)
        }
        assertThat(grid).isEqualTo(prior)
        assertThat(grid.recalculated).isEqualTo(221.0)
    }

    @Test fun failedReadFallsBackAndInvalidAidexCannotLeakAtStartup() = kotlinx.coroutines.runBlocking<Unit> {
        var reads = 0
        assertThat(MinuteGlucose.read(grid.copy(calibrated = 201.0)) { reads++; next }).isNull()
        assertThat(reads).isEqualTo(0)
        assertThat(MinuteGlucose.read(grid) { error("Offline") }).isNull()
        assertThat(MinuteGlucose.read(grid) { next }).isEqualTo(next)
        assertThat(MinuteGlucose.startupFallback(next.copy(isValid = false))).isNull()
        assertThat(MinuteGlucose.startupFallback(next.copy(sourceSensor = SourceSensor.UNKNOWN))).isNotNull()
        val error = runCatching { MinuteGlucose.read(grid) { throw kotlinx.coroutines.CancellationException() } }.exceptionOrNull()
        assertThat(error).isInstanceOf(kotlinx.coroutines.CancellationException::class.java)
    }

    @Test fun aSmoothedGridAtTheSameTimeDoesNotReplaceTheSensorValue() {
        val smooth = grid.copy(timestamp = next.timestamp, value = next.value, smoothed = 213.0)
        assertThat(MinuteGlucose.select(smooth, next, next.timestamp)?.value).isEqualTo(210.0)
        assertThat(smooth.recalculated).isEqualTo(213.0)
    }

    @Test fun otherSourcesCalibratedDataOldHistoryAndBadRowsAreNotSubstituted() {
        val now = next.timestamp + 12_000
        listOf(next.copy(timestamp = t - 60_000), next.copy(timestamp = now + 1), next.copy(isValid = false),
            next.copy(value = Double.NaN), next.copy(value = 0.0), next.copy(referenceId = 12),
            next.copy(sourceSensor = SourceSensor.UNKNOWN), null).forEach {
            assertThat(MinuteGlucose.select(grid, it, now)).isNull()
        }
        assertThat(MinuteGlucose.select(grid.copy(calibrated = 201.0), next, now)).isNull()
        assertThat(MinuteGlucose.select(grid.copy(sourceSensor = SourceSensor.UNKNOWN), next, now)).isNull()
        assertThat(MinuteGlucose.select(null, next, now)).isEqualTo(next)
    }
}
