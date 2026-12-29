package info.nightscout.pump.combov2

import app.aaps.core.interfaces.pump.PumpEnactResult
import com.google.common.truth.Truth.assertThat
import info.nightscout.comboctl.main.Pump.SetTbrOutcome
import info.nightscout.comboctl.main.Pump.VerifiedTbr
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions

class ComboDeliveryReportTest {

    @Test
    fun `a successful cancel is not a full bolus`() {
        assertThat(confirmedBolusPercent(20, 7, success = true)).isEqualTo(35)
        assertThat(confirmedBolusPercent(20, 7, success = false)).isEqualTo(35)
        assertThat(confirmedBolusPercent(20, 0, success = true)).isEqualTo(0)
    }

    @Test
    fun `unknown or invalid feedback does not confirm delivery`() {
        assertThat(confirmedBolusPercent(20, null, success = false)).isNull()
        assertThat(confirmedBolusPercent(20, null, success = true)).isNull()
        assertThat(confirmedBolusPercent(20, -1, success = false)).isNull()
        assertThat(confirmedBolusPercent(0, 0, success = true)).isNull()
        assertThat(confirmedBolusPercent(20, 20, success = false)).isNull()
    }

    @Test
    fun `only the reported full amount with a successful result is complete`() {
        assertThat(confirmedBolusPercent(20, 20, success = true)).isEqualTo(100)
        assertThat(confirmedBolusPercent(120, 119, success = true)).isEqualTo(99)
    }

    private fun checkReport(outcome: SetTbrOutcome, actual: Int, minutes: Int, cancel: Boolean) {
        val result = mock<PumpEnactResult>()
        result.recordVerifiedTbr(VerifiedTbr(outcome, actual, minutes))
        verify(result).isPercent = true
        verify(result).percent = actual
        verify(result).duration = minutes
        verify(result).isTempCancel = cancel
        // Reporting must not toggle success/enacted, perform a retry or change the delivered amount.
        verifyNoMoreInteractions(result)
    }

    @Test
    fun `readback supplies percentage and remaining minutes even for a zero rate`() {
        checkReport(SetTbrOutcome.SET_NORMAL_TBR, 130, 29, false)
        checkReport(SetTbrOutcome.SET_NORMAL_TBR, 0, 30, false)
    }

    @Test
    fun `an emulated cancellation reports the actual temp and can expire during the readback`() {
        checkReport(SetTbrOutcome.SET_EMULATED_100_TBR, 90, 15, false)
        checkReport(SetTbrOutcome.LETTING_EMULATED_100_TBR_FINISH, 110, 4, false)
        checkReport(SetTbrOutcome.LETTING_EMULATED_100_TBR_FINISH, 100, 0, true)
    }

    @Test
    fun `only the absence of a temp is reported as a cancellation`() {
        checkReport(SetTbrOutcome.SET_NORMAL_TBR, 100, 0, true)
        checkReport(SetTbrOutcome.IGNORED_REDUNDANT_100_TBR, 100, 0, true)
    }
}
