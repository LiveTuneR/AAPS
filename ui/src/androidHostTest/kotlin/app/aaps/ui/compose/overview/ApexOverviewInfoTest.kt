package app.aaps.ui.compose.overview

import app.aaps.core.data.diagnostics.PumpDiagnosticState.Link
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.overview.SmbState
import com.google.common.truth.Truth.assertThat
import kotlin.coroutines.cancellation.CancellationException
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

internal class ApexOverviewInfoTest {
    @Test fun noActivePatchCannotBeReportedAsConnected() {
        val pump = mock<Pump>()
        assertThat(currentPumpLink(pump, null, null)).isNull()
        assertThat(currentPumpLink(pump, false, Link.READY)).isNull()
        assertThat(currentPumpLink(pump, false, Link.STOPPED)).isEqualTo(Link.STOPPED)
        assertThat(currentPumpLink(null, true, Link.READY)).isNull()
        verifyNoInteractions(pump)
    }

    @Test fun theApexSnapshotDoesNotRequireAnotherDriverRead() {
        val pump = mock<Pump>()
        for (link in Link.entries) assertThat(currentPumpLink(pump, true, link)).isEqualTo(link)
        verifyNoInteractions(pump)
    }

    @Test fun medtrumConnectionAttemptIsDistinctFromAnIdleRadio() {
        val pump = mock<Pump>()
        whenever(pump.isConnected()).thenReturn(false, false, true).thenThrow(IllegalStateException())
        whenever(pump.isConnecting()).thenReturn(false, true)
        assertThat(currentPumpLink(pump, true, null)).isEqualTo(Link.DISCONNECTED)
        assertThat(currentPumpLink(pump, true, null)).isEqualTo(Link.CONNECTING)
        assertThat(currentPumpLink(pump, true, null)).isEqualTo(Link.READY)
        assertThat(currentPumpLink(pump, true, null)).isNull()
    }

    @Test fun delayedResultRequiresAnActiveModeLongEnoughAndNoRecentResult() {
        val t = 2_000_000L
        assertThat(delayedLoop(t, null, 1L)).isFalse()
        assertThat(delayedLoop(t, t - 60_000L, 1L)).isFalse()
        assertThat(delayedLoop(t, 1L, t - 660_000L)).isFalse()
        assertThat(delayedLoop(t, 1L, t + 1)).isFalse()
        assertThat(delayedLoop(t, 1L, t - 660_001L)).isTrue()
        assertThat(delayedLoop(t, 1L, null)).isTrue()
    }

    @Test fun aLateCompletionCannotHideTheNextPumpOperation() {
        val clock = kotlin.time.TestTimeSource()
        val queue = app.aaps.core.interfaces.queue.PumpCommandObservation(clock)
        val old = queue.started()
        val current = queue.started()
        clock += kotlin.time.Duration.parse("120s")
        queue.finished(old)
        assertThat(queue.state.value?.started?.elapsedNow()?.inWholeMilliseconds).isEqualTo(120_000L)
        queue.finished(current)
        assertThat(queue.state.value).isNull()
    }
    @Test
    fun currentLoopStateAndProcessedRequestStayDistinct() {
        val noRequest = OverviewDecision(requested = 0.0)
        assertThat(overviewSmbStatus(noRequest, SmbState.ON, false)).isEqualTo("ON")
        assertThat(overviewSmbStatus(noRequest, SmbState.OFF, false)).isEqualTo("OFF")
        assertThat(overviewSmbStatus(noRequest, SmbState.BLOCKED, false)).isEqualTo("BLOCKED")
        assertThat(overviewSmbStatus(noRequest, SmbState.ON, true)).isEqualTo("BLOCKED")
        val limited = OverviewDecision(requested = 0.1, constrained = 0.0)
        assertThat(overviewSmbStatus(limited, SmbState.ON, false)).isEqualTo("BLOCKED")
        assertThat(overviewSmbStatus(limited.copy(constrained = 0.1), SmbState.BLOCKED, false)).isEqualTo("BLOCKED")
    }

    private val now = 5_000_000L

    private fun runAt(time: Long, early: Boolean = false): Loop.LastRun {
        val result = mock<APSResult>()
        whenever(result.date).thenReturn(time)
        whenever(result.algorithm).thenReturn(APSResult.Algorithm.SMB)
        whenever(result.stoppedEarly).thenReturn(early)
        whenever(result.rawData()).thenReturn(RT(runningDynamicIsf = false))
        whenever(result.smb).thenReturn(0.0)
        return Loop.LastRun().also { it.request = result; it.lastAPSRun = now }
    }

    @Test
    fun cobTimestampBelongsToTheCurrentDecisionAndCannotBeInTheFuture() {
        val run = runAt(now)
        val request = checkNotNull(run.request)
        val input = mock<app.aaps.core.interfaces.aps.GlucoseStatus>()
        whenever(input.date).thenReturn(now - 12_000)
        whenever(request.glucoseStatus).thenReturn(input)
        val meal = app.aaps.core.interfaces.aps.MealData()
        whenever(request.mealData).thenReturn(meal)
        assertThat(overviewDecision(run, now).mealTiming).isNull()
        meal.cobRowAt = now - 287_000
        assertThat(overviewDecision(run, now).mealTiming?.differenceMs).isEqualTo(275_000L)
        assertThat(overviewDecision(run, now + 660_001).mealTiming).isNull()
        meal.cobRowAt = now + 1
        assertThat(overviewDecision(run, now).mealTiming).isNull()
    }

    @Test
    fun `missing stale future and early results do not become zero requests`() {
        assertThat(overviewDecision(null, now).requested).isNull()
        assertThat(overviewDecision(runAt(now - 660_001), now).requested).isNull()
        assertThat(overviewDecision(runAt(now + 1), now).requested).isNull()
        assertThat(overviewDecision(runAt(now, early = true), now).requested).isNull()
        assertThat(overviewDecision(runAt(now - 660_000), now).requested).isEqualTo(0.0)
    }

    @Test
    fun `request differs from constrained amount and neither proves delivery`() {
        val run = runAt(now)
        val before = requireNotNull(run.request)
        whenever(before.smb).thenReturn(0.15)
        run.constraintsProcessed = runAt(now).request
        val shown = overviewDecision(run, now)
        assertThat(shown.requested).isEqualTo(0.15)
        assertThat(shown.constrained).isEqualTo(0.0)
        assertThat(overviewSmbStatus(shown, enabled = true, reconciliation = false)).isEqualTo("BLOCKED")
        run.constraintsProcessed = runAt(now - 1).request
        assertThat(overviewDecision(run, now).constrained).isNull()
    }

    @Test
    fun `zero request alone does not establish a block or an active mode`() {
        val result = OverviewDecision(requested = 0.0, constrained = 0.0)
        assertThat(overviewSmbStatus(result, enabled = true, reconciliation = false)).isNull()
        assertThat(overviewSmbStatus(result, enabled = false, reconciliation = false)).isEqualTo("OFF")
        assertThat(overviewSmbStatus(result, enabled = true, reconciliation = true)).isEqualTo("BLOCKED")
    }

    @Test
    fun `pump display failures become unavailable but cancellation propagates`() {
        assertThat(pumpDisplayValue<Boolean> { error("not initialized") }).isNull()
        assertThrows(CancellationException::class.java) {
            pumpDisplayValue<Boolean> { throw CancellationException("screen closed") }
        }
    }
}
