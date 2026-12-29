package app.aaps.ui.compose.overview

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.aps.*
import app.aaps.core.interfaces.overview.graph.BgDataPoint
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.core.interfaces.overview.graph.BgType
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

internal class ForecastReviewTest {
    private val now = 9000000L
    private val facts = SmbObservation(86.0, 112.0, true)
    private fun samples() = (0..10).map {
        BgDataPoint(now - it * 60_000L, 140.0 - 2 * it, BgRange.IN_RANGE, BgType.REGULAR)
    }

    @Test fun contiguousSamplesAndDisplayUnits() {
        val points = samples()
        assertThat(observedRise(points, GlucoseUnit.MGDL, now, now)).isEqualTo(20.0)
        val mmol = points.reversed().map { it.copy(value = it.value * Constants.MGDL_TO_MMOLL) }
        assertThat(observedRise(mmol, GlucoseUnit.MMOL, now, now)).isWithin(0.001).of(20.0 * Constants.MGDL_TO_MMOLL)
        for (increase in listOf(17.99, 18.0, 19.0)) {
            val mg = points.toMutableList().apply { set(0, first().copy(value = last().value + increase)) }
            val mm = mg.map { it.copy(value = it.value * Constants.MGDL_TO_MMOLL) }
            assertThat(observedRise(mg, GlucoseUnit.MGDL, now, now) != null).isEqualTo(increase >= 18.0)
            assertThat(observedRise(mm, GlucoseUnit.MMOL, now, now) != null).isEqualTo(increase >= 18.0)
        }
        assertThat(observedRise(points.map { it.copy(value = 134.0) }, GlucoseUnit.MGDL, now, now)).isNull()
        assertThat(observedRise(points.mapIndexed { i,p -> if (i == 5) p.copy(value = 140.0) else p },
            GlucoseUnit.MGDL, now, now)).isNull()
    }

    @Test fun unknownDuplicateSyntheticStaleAndFutureAreExcluded() {
        val p = samples()
        listOf(p.drop(1), p + p.first(), p + p.first().copy(value = 65.0),
            p.drop(1) + p.first().copy(filledGap = true),
            p.drop(1) + p.first().copy(type = BgType.BUCKETED),
            p.drop(1) + p.first().copy(value = Double.NaN),
            p.drop(1) + p.first().copy(timestamp = now - 1)).forEach {
            assertThat(observedRise(it, GlucoseUnit.MGDL, now, now)).isNull()
        }
        assertThat(observedRise(p, GlucoseUnit.MGDL, now, now + 120000L)).isNull()
        assertThat(observedRise(p, GlucoseUnit.MGDL, now, now - 1L)).isNull()
    }

    @Test fun neverInventAPredictionOrMixTwoDecisions() {
        val result = mock<APSResult>()
        whenever(result.algorithm).thenReturn(APSResult.Algorithm.SMB)
        whenever(result.date).thenReturn(now)
        whenever(result.glucoseStatus).thenReturn(GlucoseStatusSMB(140.0, date = now - 10_000))
        val row = MutableList(8) { 140 + it }
        val raw = RT(runningDynamicIsf = false, eventualBG = 198.0, predBGs = Predictions(COB = row))
        fun review(time: Long = now) = forecastReview(result, raw, now, time, 0.0, null)
        assertThat(review()).isNull()
        raw.smbObservation = facts
        val shown = checkNotNull(review())
        row[3] = 300
        assertThat(shown.cob).isEqualTo(ForecastRow(143,146,null))
        assertThat(shown.uam).isNull()
        assertThat(shown.minimumMgdl).isEqualTo(86.0)
        assertThat(shown.guardMgdl).isEqualTo(112.0)
        assertThat(shown.eventualMgdl).isEqualTo(198.0)
        assertThat(shown.reason).isEqualTo(SmbDisplayReason.NO_REQUEST)
        raw.insulinReq = -0.5
        assertThat(review()?.reason).isEqualTo(SmbDisplayReason.NO_ADDITIONAL_NEED)
        assertThat(review(now + 420001)).isNull()
        assertThat(review(now - 1)).isNull()
        raw.smbObservation = facts.copy(guardMgdl = Double.NaN)
        assertThat(review()).isNull()
        raw.smbObservation = facts
        whenever(result.algorithm).thenReturn(APSResult.Algorithm.AUTO_ISF)
        assertThat(review()).isNull()
        whenever(result.algorithm).thenReturn(APSResult.Algorithm.SMB)
        whenever(result.stoppedEarly).thenReturn(true)
        assertThat(review()).isNull()
    }

    @Test fun noSilentInferenceFromZeroRequest() {
        fun status(f: SmbObservation) = smbDisplayReason(f, 0.0, 0.0)
        assertThat(status(facts)).isEqualTo(SmbDisplayReason.NO_REQUEST)
        assertThat(smbDisplayReason(facts, 0.0, null, Double.NaN)).isEqualTo(SmbDisplayReason.NO_REQUEST)
        assertThat(smbDisplayReason(facts.copy(intervalWaiting = true), 0.0, null, 0.0)).isEqualTo(SmbDisplayReason.NO_ADDITIONAL_NEED)
        assertThat(smbDisplayReason(facts.copy(iobLimited = true), 0.0, null, 0.0)).isEqualTo(SmbDisplayReason.IOB_LIMIT)
        assertThat(status(facts.copy(eligibleAtStart = false))).isEqualTo(SmbDisplayReason.NOT_ELIGIBLE)
        assertThat(status(facts.copy(iobBlocked = true))).isEqualTo(SmbDisplayReason.IOB_LIMIT)
        assertThat(status(facts.copy(intervalWaiting = true))).isEqualTo(SmbDisplayReason.WAIT)
        assertThat(status(facts.copy(preventedByForecast = true))).isEqualTo(SmbDisplayReason.LOW_FORECAST)
        assertThat(status(facts.copy(belowStep = true))).isEqualTo(SmbDisplayReason.BELOW_STEP)
        assertThat(status(facts.copy(excessiveDelta = true))).isEqualTo(SmbDisplayReason.LARGE_CHANGE)
        assertThat(smbDisplayReason(facts, 0.1, null)).isEqualTo(SmbDisplayReason.REQUEST_ONLY)
        assertThat(smbDisplayReason(facts, 0.1, 0.0)).isEqualTo(SmbDisplayReason.HELD)
        assertThat(smbDisplayReason(facts, 0.1, 0.05)).isEqualTo(SmbDisplayReason.ADJUSTED)
        assertThat(smbDisplayReason(facts, 0.1, 0.1)).isEqualTo(SmbDisplayReason.PROCESSED)
    }
}
