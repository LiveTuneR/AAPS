package app.aaps.plugins.main.iob

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.plugins.aps.openAPS.DeltaCalculator
import app.aaps.plugins.aps.openAPSAutoISF.GlucoseStatusCalculatorAutoIsf
import app.aaps.plugins.aps.openAPSSMB.GlucoseStatusCalculatorSMB
import app.aaps.plugins.main.iob.iobCobCalculator.data.AutosensDataStoreObject
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.whenever
import kotlin.math.min
import kotlin.math.roundToLong

/** Real bucketing and both status calculators. No pump, glucose writes, or insulin decisions. */
class LumiLoopInputTest : TestBaseWithProfile() {
    private val anchor = 1_798_000_020_000L
    private val store = AutosensDataStoreObject()
    private lateinit var smb: GlucoseStatusCalculatorSMB
    private lateinit var auto: GlucoseStatusCalculatorAutoIsf

    @BeforeEach fun clockAndStore() {
        whenever(iobCobCalculator.ads).thenReturn(store)
        doReturn(anchor).whenever(dateUtil).now()
        val deltas = DeltaCalculator(aapsLogger)
        smb = GlucoseStatusCalculatorSMB(aapsLogger, iobCobCalculator, dateUtil, decimalFormatter, deltas)
        auto = GlucoseStatusCalculatorAutoIsf(aapsLogger, iobCobCalculator, dateUtil, decimalFormatter, deltas)
    }

    private fun sample(minutesAgo: Int, mg: Double = 110.0) =
        GV(timestamp = anchor - minutesAgo * 60_000L, value = mg, raw = null, noise = null,
            trendArrow = TrendArrow.NONE, sourceSensor = SourceSensor.AIDEX)

    private fun publish(readings: List<GV>) {
        // This is the DAO contract: newest sample first, regardless of arrival order.
        store.bgReadings = readings.sortedByDescending { it.timestamp }
        store.createBucketedData(aapsLogger, dateUtil)
    }

    @Test fun minuteGridMatchesTheOriginalBracketSearchAndNeedsOneForwardPass() {
        val source = (0..2040).filterNot { it in 430..509 || it in 840..847 }.map { minute ->
            sample(minute, 100.0 + minute % 47).copy(
                timestamp = anchor - minute * 60_000L + (if (minute < 3 || minute % 4 == 0) 0L else (minute % 7 - 3) * 1_000L),
                sourceSensor = if (minute < 661) SourceSensor.AIDEX else SourceSensor.LIBRE_1
            )
        }.toMutableList()
        source.add(1, source.first().copy(value = 104.0))
        source.add(21, source[20].copy(value = 104.0))
        var reads = 0
        store.bgReadings = object : AbstractList<GV>() {
            override val size get() = source.size
            override fun get(index: Int): GV = source[index].also { reads++ }
        }
        store.referenceTime = anchor
        store.createBucketedData(aapsLogger, dateUtil)
        val grid = requireNotNull(store.bucketedData)
        val optimized = reads
        reads = 0
        assertThat(grid).hasSize(409)
        grid.forEachIndexed { index, bucket ->
            val time = anchor - index * 300_000L
            assertThat(bucket.timestamp).isEqualTo(time)
            val newer = requireNotNull(store.findNewer(time))
            val older = requireNotNull(store.findOlder(time))
            if (newer.timestamp == older.timestamp) {
                assertThat(bucket.value).isEqualTo(newer.value)
                assertThat(bucket.sourceSensor).isEqualTo(newer.sourceSensor)
                assertThat(bucket.filledGap).isFalse()
            } else {
                val distance = newer.timestamp - time
                val expected = newer.value - distance.toDouble() / (newer.timestamp - older.timestamp) * (newer.value - older.value)
                assertThat(bucket.value).isEqualTo(expected.roundToLong().toDouble())
                assertThat(bucket.sourceSensor).isEqualTo(if (newer.sourceSensor == older.sourceSensor) newer.sourceSensor else SourceSensor.UNKNOWN)
                assertThat(bucket.filledGap).isEqualTo(min(distance, time - older.timestamp) > 30_000L)
            }
        }
        println("LUMI_GRID samples=${source.size} buckets=${grid.size} referenceReads=$reads optimizedReads=$optimized")
        assertThat(optimized).isLessThan(source.size * 5)
        assertThat(optimized * 50).isLessThan(reads)
    }

    @Test fun delayedHistoryCannotMakeAStaleSensorCurrentInEitherCalculator() {
        publish((10..415).map { sample(it) })
        assertThat(store.lastBg()?.timestamp).isEqualTo(anchor - 600_000L)
        assertThat(smb.getGlucoseStatusData(false)).isNull()
        assertThat(auto.getGlucoseStatusData(false)).isNull()
        assertThat(smb.getGlucoseStatusData(true)?.date).isEqualTo(anchor - 600_000L)
    }

    @Test fun lowAtTheSensorFloorIsNotAveragedIntoANormalLookingValue() {
        val low = sample(0, 39.0).copy(sourceSensor = SourceSensor.DEXCOM_G6)
        val other = sample(0, 100.0)
        for (pair in listOf(listOf(low, other), listOf(other, low))) {
            publish(pair + (1..5).map { sample(it * 5) })
            assertThat(store.lastBg()?.value).isEqualTo(39.0)
            assertThat(store.lastBg()?.sourceSensor).isEqualTo(SourceSensor.DEXCOM_G6)
            assertThat(store.bgReadings.take(2)).containsExactlyElementsIn(pair)
        }
        publish(listOf(sample(0, 120.0), other) + (1..5).map { sample(it * 5) })
        assertThat(store.lastBg()?.value).isEqualTo(110.0)
    }

    @Test fun gapFillOlderThanTheTrendWindowCannotMoveTheLiveAnchorOrItsDelta() {
        val recent = (0..60).map { sample(it, 160.0 - it) }
        publish(recent)
        val before = requireNotNull(smb.getGlucoseStatusData(false))
        val beforeAuto = requireNotNull(auto.getGlucoseStatusData(false))
        publish((61..465).map { sample(it, 93.0) } + recent)
        val after = requireNotNull(smb.getGlucoseStatusData(false))
        val afterAuto = requireNotNull(auto.getGlucoseStatusData(false))
        assertThat(after.date).isEqualTo(anchor)
        assertThat(after.glucose).isEqualTo(160.0)
        assertThat(after.delta).isEqualTo(before.delta)
        assertThat(afterAuto.date).isEqualTo(anchor)
        assertThat(afterAuto.glucose).isEqualTo(160.0)
        assertThat(afterAuto.delta).isEqualTo(beforeAuto.delta)
    }

    @Test fun anEmptyOrSingleMinuteAfterAResetDoesNotSupplyAnInventedTrend() {
        for (points in listOf(emptyList(), listOf(sample(0)), listOf(sample(0), sample(1)))) {
            publish(points)
            assertThat(smb.getGlucoseStatusData(false)).isNull()
            assertThat(auto.getGlucoseStatusData(false)).isNull()
        }
    }

    @Test fun freshMinuteDataAfterAnOutageReachesBothStatusCalculators() {
        val old = (25..85).map { sample(it) }
        publish(old)
        assertThat(smb.getGlucoseStatusData(false)).isNull()
        publish(old + (0..24).map { sample(it, 140.0 - it) })
        assertThat(smb.getGlucoseStatusData(false)?.date).isEqualTo(anchor)
        assertThat(auto.getGlucoseStatusData(false)?.date).isEqualTo(anchor)
        assertThat(smb.getGlucoseStatusData(false)?.glucose).isEqualTo(140.0)
        assertThat(auto.getGlucoseStatusData(false)?.glucose).isEqualTo(140.0)
    }
}
