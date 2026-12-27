package app.aaps.ui.compose.stats

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId

internal class DailyProfileTest {
    private val today = LocalDate.of(2025, 4, 1)
    private val zone = ZoneId.of("Europe/Berlin")
    private fun bg(daysAgo: Long, minute: Int, value: Double) = GV(
        timestamp = today.minusDays(daysAgo).atStartOfDay(zone).plusMinutes(minute.toLong()).toInstant().toEpochMilli(),
        raw = null, value = value, trendArrow = TrendArrow.NONE, noise = null, sourceSensor = SourceSensor.UNKNOWN
    )

    @Test
    fun `daily weighting ignores sampling cadence and never fills empty intervals`() {
        val samples = listOf(bg(1, 0, 100.0), bg(2, 0, 120.0), bg(3, 0, 150.0)) +
            (0..14).map { bg(4, it, 200.0) }
        val result = dailyProfile(today, zone, samples)
        assertThat(result.intervals.keys).containsExactly(15, 30, 60)
        result.intervals.forEach { (step, bands) ->
            assertThat(bands.size).isEqualTo(1440 / step)
            assertThat(bands.first()).isEqualTo(ProfileBand(100.0, 120.0, 150.0, 4, 0))
            assertThat(bands.drop(1).all { it == null }).isTrue()
        }
        assertThat(result.coverage.first { it.day == today.minusDays(4) }.observed).isEqualTo(3)
    }

    @Test
    fun `archived samples are marked by date and interval without filling neighbours`() {
        val result = dailyProfile(today, zone, listOf(bg(1, 0, 130.0).copy(id = -1), bg(1, 30, 95.0)))
        assertThat(result.coverage.last().imported).isEqualTo(1)
        val slots = result.intervals.getValue(15)
        assertThat(slots.first()?.imported).isEqualTo(1)
        assertThat(slots[1]).isNull()
        assertThat(slots[2]?.imported).isEqualTo(0)
    }

    @Test
    fun `calendar boundaries deduplication validity and daylight saving coverage`() {
        val result = dailyProfile(today, zone, listOf(bg(0, 0, 200.0), bg(15, 0, 150.0), bg(14, 0, 98.0),
            bg(14, 0, 100.0), bg(1, 0, Double.NaN), bg(1, 10, 170.0).copy(isValid = false)))
        assertThat(result.coverage).hasSize(14)
        assertThat(result.coverage.sumOf { it.observed }).isEqualTo(1)
        assertThat(result.coverage.first().observed).isEqualTo(1)
        assertThat(result.coverage.first { it.day == today.minusDays(2) }.possible).isEqualTo(276)
        assertThat(result.intervals.getValue(15).first()?.middle).isEqualTo(98.0)
    }
}
