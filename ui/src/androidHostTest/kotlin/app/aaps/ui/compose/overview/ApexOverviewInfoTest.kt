package app.aaps.ui.compose.overview

import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.aps.RT
import com.google.common.truth.Truth.assertThat
import kotlin.coroutines.cancellation.CancellationException
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

internal class ApexOverviewInfoTest {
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
