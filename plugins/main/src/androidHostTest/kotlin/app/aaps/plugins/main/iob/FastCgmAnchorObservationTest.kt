package app.aaps.plugins.main.iob

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.plugins.main.iob.iobCobCalculator.data.AutosensDataStoreObject
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * Characterize the upstream calculation grid, not a requirement to keep this lag.
 * Synthetic timestamps are deliberately independent of the wall clock. This observes lastBg(),
 * not freshness, the loop, commands or delivery. New raw input is reloaded on every pass.
 */
class FastCgmAnchorObservationTest : TestBaseWithProfile() {

    private val minute = 60_000L
    private val start = (12 * 60 + 1) * minute + 17_000L

    private data class Observation(
        val latestReading: Long,
        val latestBucket: Long,
        val bucketValue: Double,
        val interpolated: Boolean,
        val anchor: Long
    )

    private fun reload(store: AutosensDataStoreObject, step: Int, elapsed: Int): Observation {
        // Forty minutes of history and changing values distinguish an old bucket from a new reading.
        store.bgReadings = (elapsed downTo -40 step step).map { offset ->
            GV(
                timestamp = start + offset * minute, raw = null, noise = null, value = 120.0 + offset,
                trendArrow = TrendArrow.FLAT, sourceSensor = SourceSensor.AIDEX
            )
        }
        store.createBucketedData(aapsLogger, dateUtil)
        val raw = store.getBgReadingsDataTableCopy().first()
        val bucket = requireNotNull(store.lastBg())
        assertThat(raw.value).isEqualTo(120.0 + elapsed)
        assertThat(store.getBucketedDataTableCopy()?.first()?.timestamp).isEqualTo(bucket.timestamp)
        return Observation(raw.timestamp, bucket.timestamp, bucket.value, bucket.filledGap, store.referenceTime)
    }

    private fun observe(step: Int, expectedBuckets: List<Int>) {
        var live = AutosensDataStoreObject()
        val reused = AutosensDataStoreObject()
        expectedBuckets.forEachIndexed { index, bucketOffset ->
            val elapsed = step * index
            val observed = reload(live, step, elapsed)
            val expected = Observation(
                latestReading = start + elapsed * minute,
                latestBucket = start + bucketOffset * minute,
                bucketValue = 120.0 + bucketOffset,
                interpolated = bucketOffset % step != 0,
                anchor = start
            )
            assertThat(observed).isEqualTo(expected)
            // Simulate a pass that was not published. Reuse the same store for every reload.
            assertThat(reload(reused, step, elapsed)).isEqualTo(expected)
            val copy = live.clone() as AutosensDataStoreObject
            assertThat(copy.referenceTime).isEqualTo(start)
            // An unchanged reload after cloning must not advance either timestamp.
            assertThat(reload(copy, step, elapsed)).isEqualTo(expected)
            live = copy
            // A fresh object has no previous anchor. This is a comparator, not a change to the driver.
            val fresh = reload(AutosensDataStoreObject(), step, elapsed)
            assertThat(fresh.latestBucket).isEqualTo(observed.latestReading)
            assertThat(fresh.interpolated).isFalse()
        }
    }

    @Test
    fun oneMinuteReadingsAdvanceBeforeTheNextGridPoint() {
        observe(step = 1, expectedBuckets = listOf(0, 0, 0, 0, 0, 5))
    }

    @Test
    fun twoMinuteReadingsCanBracketAnInterpolatedGridPoint() {
        observe(step = 2, expectedBuckets = listOf(0, 0, 0, 5, 5, 10))
    }
}
