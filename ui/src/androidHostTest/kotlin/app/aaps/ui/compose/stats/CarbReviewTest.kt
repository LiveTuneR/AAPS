package app.aaps.ui.compose.stats

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

internal class CarbReviewTest {
    private val t = 500_000_000L
    private fun at(minutes: Int) = t + minutes * 60_000L
    private fun carbs(min: Int) = CA(timestamp = at(min), duration = 0L, amount = 32.5)
    private fun bg(min: Int) = GV(timestamp = at(min), raw = null, value = 80.0 + min, trendArrow = TrendArrow.NONE, noise = null, sourceSensor = SourceSensor.UNKNOWN)
    private fun dose(min: Int, type: BS.Type) = BS(timestamp = at(min), amount = 1.0, type = type, iCfg = ICfg("test", 0L, 0L))

    @Test fun sevenDayExportRetainsOlderLabelsAndIgnoresViewFilter() {
        val rows = listOf(-7 * 1440 - 1, -6 * 1440, -180, -10).mapIndexed { i, minute ->
            carbs(minute).copy(id = i + 1L, dateCreated = t - 1)
        }
        val tags = rows.zip(listOf(MealTag.UNKNOWN, MealTag.WITH_FOOD, MealTag.WITHOUT_FOOD, MealTag.LOW_TREATMENT))
            .associate { (row, label) -> reviewKey(row)!! to label }
        val week = carbReview(t, rows, emptyList(), emptyList(), at(-7 * 1440))
        val csv = mealCsv(week.events, tags)
        assertThat(week.events).hasSize(3)
        assertThat(carbReview(t, rows, emptyList(), emptyList()).events).hasSize(2)
        assertThat(csv).contains(",WITH_FOOD,")
        assertThat(csv).contains(",WITHOUT_FOOD,")
        assertThat(csv).contains(",LOW_TREATMENT,")
        assertThat(csv).doesNotContain("UNKNOWN")
    }

    @Test
    fun `local labels cannot move across reused ids or changed event details`() {
        val saved = carbs(0).copy(id = 8, dateCreated = 123)
        val key = reviewKey(saved)
        assertThat(key).isNotNull()
        assertThat(reviewKey(saved.copy(notes = "edited"))).isEqualTo(key)
        assertThat(reviewKey(saved.copy(dateCreated = 456))).isNotEqualTo(key)
        assertThat(reviewKey(saved.copy(timestamp = at(5)))).isNotEqualTo(key)
        assertThat(reviewKey(saved.copy(duration = 1L))).isNotEqualTo(key)
        assertThat(reviewKey(saved.copy(amount = 12.0))).isNotEqualTo(key)
        assertThat(reviewKey(carbs(0))).isNull()
    }

    @Test
    fun `tags require manual selection and the trace preserves gaps`() {
        val row = carbReview(at(250), listOf(carbs(-170), carbs(0)), emptyList(),
            listOf(bg(-1), bg(1), bg(2), bg(200))).events.first()
        assertThat(row.matches(ReviewFilter.REPEAT, MealTag.UNKNOWN)).isTrue()
        assertThat(row.matches(ReviewFilter.WITHOUT_FOOD, MealTag.UNKNOWN)).isFalse()
        assertThat(row.matches(ReviewFilter.WITHOUT_FOOD, MealTag.WITHOUT_FOOD)).isTrue()
        assertThat(row.matches(ReviewFilter.LOW_TREATMENT, MealTag.LOW_TREATMENT)).isTrue()
        assertThat(row.matches(ReviewFilter.WITHOUT_FOOD, MealTag.LOW_TREATMENT)).isFalse()
        assertThat(row.matches(ReviewFilter.WITH_FOOD, MealTag.LOW_TREATMENT)).isFalse()
        assertThat(row.matches(ReviewFilter.GAPS, MealTag.UNKNOWN)).isTrue()
        assertThat(row.trace.map { it.offsetMs }).containsExactly(60_000L, 120_000L, 12_000_000L).inOrder()
    }

    @Test
    fun `96 hours uses event times and excludes invalid future and negative entries`() {
        val events = listOf(carbs(-5760), carbs(-5761), carbs(1), carbs(-1).copy(isValid = false), carbs(-3).copy(amount = -4.0))
        val row = carbReview(t, events, emptyList(), emptyList()).events.single()
        assertThat(row.time).isEqualTo(t - REVIEW_LENGTH)
        assertThat(row.glucose).containsExactly(null, null, null, null, null)
        assertThat(row.gaps).isTrue()
    }

    @Test
    fun `sensor samples use the last available value with a hard tolerance and no interpolation`() {
        val events = listOf(carbs(0), carbs(18).copy(duration = 120_000L))
        val values = listOf(bg(57), bg(59), bg(-3), bg(121), bg(120).copy(isValid = false), bg(180))
        val rows = carbReview(at(210), events, emptyList(), values).events
        assertThat(rows.first().previousMinutes).isEqualTo(18)
        assertThat(rows.first().extended).isTrue()
        assertThat(rows.first().overlaps).isFalse()
        assertThat(rows.last().overlaps).isTrue()
        assertThat(rows.last().glucose).containsExactly(77.0, 139.0, null, 260.0, null).inOrder()
        assertThat(rows.last().gaps).isTrue()
    }

    @Test
    fun `one archived sample can be shown in two windows but is counted only once`() {
        val review = carbReview(at(250), listOf(carbs(0), carbs(60)), emptyList(), listOf(bg(60).copy(id = -1)))
        assertThat(review.imported).isEqualTo(1)
        assertThat(review.events.first().importedHours).containsExactly(0)
        assertThat(review.events.last().importedHours).containsExactly(1)
        assertThat(review.events.all { it.trace.single().imported }).isTrue()
    }

    @Test
    fun `a pending hour never borrows a reading from the future`() {
        val row = carbReview(at(59), listOf(carbs(0)), listOf(dose(60, BS.Type.SMB)), (0..60).map(::bg)).events.single()
        assertThat(row.incomplete).isTrue()
        assertThat(row.glucose).containsExactly(80.0, null, null, null, null).inOrder()
        assertThat(row.smbCount).isEqualTo(0)
        assertThat(row.gaps).isFalse()
    }

    @Test
    fun `only positive valid nonbasal boluses are counted within their separate windows`() {
        val doses = listOf(
            dose(-30, BS.Type.NORMAL), dose(30, BS.Type.NORMAL), dose(-31, BS.Type.NORMAL),
            dose(0, BS.Type.PRIMING), dose(-1, BS.Type.SMB), dose(180, BS.Type.SMB), dose(241, BS.Type.SMB),
            dose(0, BS.Type.NORMAL).copy(isBasalInsulin = true), dose(15, BS.Type.SMB).copy(isValid = false),
            dose(1, BS.Type.SMB).copy(amount = 0.0)
        )
        val row = carbReview(at(250), listOf(carbs(0)), doses, (0..240 step 5).map(::bg)).events.single()
        assertThat(row.normalCount).isEqualTo(2)
        assertThat(row.smbCount).isEqualTo(1)
        assertThat(row.incomplete).isFalse()
        assertThat(row.gaps).isFalse()
    }

    @Test
    fun `extended entries keep their start and duration separate from the primary entry`() {
        val now = at(300)
        val inputs = listOf(
            carbs(0), carbs(60).copy(duration = 180 * 60_000L), carbs(18),
            carbs(90).copy(duration = 20 * 60_000L), carbs(241).copy(duration = 20 * 60_000L)
        )
        val boluses = listOf(dose(60, BS.Type.SMB), dose(59, BS.Type.SMB), dose(31, BS.Type.SMB), dose(-1, BS.Type.SMB))
        val readings = listOf(bg(10), bg(119).copy(id = -1), bg(120).copy(value = 199.0), bg(241))
        val entries = carbReview(now, inputs, boluses, readings).events
        val row = entries.last()
        assertThat(row.laterExtended.map { it.at }).containsExactly(at(60), at(90)).inOrder()
        assertThat(row.laterExtended.first().durationMs).isEqualTo(180 * 60_000L)
        assertThat(row.grams).isEqualTo(32.5)
        assertThat(row.firstSmbAt).isEqualTo(at(31))
        assertThat(row.smbCount).isEqualTo(3)
        assertThat(row.firstHourSmbCount).isEqualTo(2)
        assertThat(row.observedPeak).isEqualTo(ReviewPoint(119 * 60_000L, 199.0, true))
        assertThat(entries.first().observedPeak?.offsetMs).isEqualTo(0)
    }

    @Test
    fun `future extended records and nonfinite entries are not past observations`() {
        // The constructor validates the initial value. Simulate a bad later update to this mutable row.
        val records = listOf(carbs(0), carbs(15).copy(duration = 60_000L), carbs(1).apply { amount = Double.NaN })
        val row = carbReview(at(10), records, listOf(dose(5, BS.Type.SMB).copy(amount = Double.POSITIVE_INFINITY)), emptyList()).events.single()
        assertThat(row.laterExtended).isEmpty()
        assertThat(row.firstSmbAt).isNull()
        assertThat(row.observedPeak).isNull()
    }

    @Test
    fun `export uses stable units and excludes identity personal notes and invented samples`() {
        val record = carbs(0).copy(id = 123, notes = "example-sensitive")
        val key = requireNotNull(reviewKey(record))
        val data = carbReview(at(90), listOf(record), emptyList(), listOf(bg(0), bg(60).copy(id = -1)))
        val csv = mealCsv(data.events, mapOf(key to MealTag.WITHOUT_FOOD))
        assertThat(csv).doesNotContain("example-sensitive")
        assertThat(csv).doesNotContain(key)
        val fields = csv.lineSequence().drop(1).first().split(',')
        assertThat(fields).hasSize(19)
        assertThat(fields[2]).isEqualTo("WITHOUT_FOOD")
        val low = mealCsv(data.events, mapOf(key to MealTag.LOW_TREATMENT))
        assertThat(low.lineSequence().drop(1).first().split(',')[2]).isEqualTo("LOW_TREATMENT")
        assertThat(fields.drop(9)).containsExactly("80.0", "AAPS", "140.0", "LUMI_ARCHIVE", "", "", "", "", "", "").inOrder()
    }
}
