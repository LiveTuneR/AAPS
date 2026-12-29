package app.aaps.ui.compose.overview

import app.aaps.core.interfaces.overview.graph.BgDataPoint
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.core.interfaces.overview.graph.BgType
import app.aaps.core.interfaces.overview.graph.GraphDataPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OverviewEvidenceTest {

    private val now = 1_700_000_000_000L
    private val hour = 3_600_000L

    private fun sample(at: Long, value: Double = 5.2, type: BgType = BgType.REGULAR, filled: Boolean = false) =
        BgDataPoint(at, value, BgRange.IN_RANGE, type, filled)

    @Test fun clockTicksReuseOneTimelineAndReevaluateBothWindowEdges() {
        val timeline = OverviewTimeline(listOf(sample(now + 60000),sample(now),sample(now, 6.0),sample(now - 24 * hour + 1)),
            listOf(sample(now - 1, type = BgType.BUCKETED), sample(now + 60000, type = BgType.BUCKETED)))
        val current = timeline.at(now)
        assertTrue(current.conflictingLatest)
        assertEquals(2,current.timestamps)
        assertNull(current.sensorTiming(now, now, now))
        val next = timeline.at(now + 60000)
        assertFalse(next.conflictingLatest)
        assertEquals(2,next.timestamps)
        assertEquals(now+60000,next.lastBucket?.timestamp)
        assertTrue(next.sensorTiming(now,now,now+60000)!!.newerThanCalculation)
        assertEquals(0,timeline.at(now + 25 * hour).timestamps)
    }

    @Test fun sensorTimingDoesNotConfuseNewerMeasurementsWithDeliveryDelay() {
        val data = overviewEvidence(listOf(sample(now-5000)),emptyList(),now)
        assertFalse(data.sensorTiming(now-60_000, now, now)!!.newerThanCalculation)
        assertTrue(data.sensorTiming(now-60_000, now-10_000, now)!!.newerThanCalculation)
        assertNull(data.sensorTiming(now-420_001, now, now))
        assertNull(data.sensorTiming(now,now-1,now))
        assertNull(data.sensorTiming(now,now+1,now))
        assertNull(data.sensorTiming(now,now,now+420_000))
    }

    @Test
    fun emptyWindowHasNoInventedDuration() {
        val data = overviewEvidence(emptyList(), emptyList(), now)
        assertEquals(0, data.timestamps)
        assertNull(data.lastReading)
        assertNull(data.lastBucket)
        assertNull(data.longest)
        assertFalse(data.hours.any { it })
    }

    @Test
    fun excludesPredictionsFillsAndFutureSamples() {
        val filled = sample(now, type = BgType.BUCKETED, filled = true)
        val data = overviewEvidence(
            listOf(sample(now - hour), filled, sample(now, filled = true), sample(now, type = BgType.IOB_PREDICTION),
                   sample(now + 1), sample(now, Double.NaN), sample(now, 0.0)),
            listOf(filled, sample(now + 1, type = BgType.BUCKETED)), now
        )
        assertEquals(1, data.timestamps)
        assertEquals(now - hour, data.lastReading?.timestamp)
        assertEquals(filled, data.lastBucket)
        assertNull(data.longest)
    }

    @Test
    fun unorderedHistoryHasOneEntryPerTimestampAndNoExtrapolation() {
        val recent = sample(now - 15_000)
        val early = sample(now - 7 * hour)
        val data = overviewEvidence(listOf(recent, early, recent, sample(now - 6 * hour)), emptyList(), now)
        assertEquals(3, data.timestamps)
        assertEquals(ReadingInterval(now - 6 * hour, recent.timestamp), data.longest)
        assertEquals(3, data.hours.count { it })
        assertEquals(recent, data.lastReading)
    }

    @Test
    fun intervalExcludesStartingInstantAndIncludesNow() {
        val data = overviewEvidence(listOf(sample(now - 24 * hour), sample(now - 24 * hour + 1), sample(now)), emptyList(), now)
        assertEquals(2, data.timestamps)
        assertEquals(24, data.hours.size)
        assertTrue(data.hours.first() && data.hours.last())
    }

    @Test
    fun conflictingValuesAtNewestTimeAreNotResolvedByListOrder() {
        val data = overviewEvidence(listOf(sample(now), sample(now, 6.0), sample(now - hour)), emptyList(), now)
        assertTrue(data.conflictingLatest)
        assertNull(data.lastReading)
        assertEquals(2, data.timestamps)
    }

    @Test
    fun stepSeriesRespectsGapsInCoverageAndRealZero() {
        val steps = listOf(GraphDataPoint(now - hour, 0.0), GraphDataPoint(now, 1.0))
        assertNull(overviewRateAt(steps, now - 2 * hour))
        assertEquals(0.0, overviewRateAt(steps, now - 1))
        assertEquals(1.0, overviewRateAt(steps, now))
        assertNull(overviewRateAt(steps, now + 1))
        assertNull(overviewRateAt(listOf(GraphDataPoint(now, Double.NaN)), now))
    }
}
