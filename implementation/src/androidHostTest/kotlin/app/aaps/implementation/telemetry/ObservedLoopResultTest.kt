package app.aaps.implementation.telemetry

import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.telemetry.TherapyEventType
import app.aaps.core.interfaces.telemetry.TherapyTelemetry
import com.google.common.truth.Truth.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*

class ObservedLoopResultTest {
    private val raw = Any()
    private val request = mock<APSResult> {
        on { rawData() } doReturn raw
        on { date } doReturn 100L
        on { smb } doReturn .2
    }
    private val limit = mock<Constraint<Double>>()
    private val checked = mock<APSResult> {
        on { rawData() } doReturn raw
        on { smbConstraint } doReturn limit
        on { smb } doReturn .15
    }
    private val run = Loop.LastRun().also {
        it.request = request
        it.constraintsProcessed = checked
        it.lastAPSRun = 101L
    }
    private val telemetry = mock<TherapyTelemetry>()
    private val observer = ObservedLoopResult(telemetry)

    @Test fun onlyACompleteResponseOfThisExactCalculationIsReportedOnce() {
        observer.calculation(request, "same")
        observer.observe(run)
        run.lastSMBRequest = 101L
        run.lastSMBEnact = 105L
        run.smbSetByPump = mock {
            on { success } doReturn true
            on { bolusDelivered } doReturn .1
        }
        repeat(3) { observer.observe(run) }
        val values = argumentCaptor<JSONObject>()
        verify(telemetry).record(eq(TherapyEventType.CONSTRAINT), values.capture(), isNull(), eq("same"))
        assertThat(values.lastValue.getDouble("smbConstrained")).isEqualTo(.15)
        verify(telemetry).record(eq(TherapyEventType.PUMP_RESULT), values.capture(), isNull(), eq("same"))
        assertThat(values.lastValue.getDouble("smbDelivered")).isEqualTo(.1)
        verifyNoMoreInteractions(telemetry)
    }

    @Test fun sameClockOrSameGlucoseCannotJoinDifferentRequestsOrClones() {
        observer.calculation(request,"first")
        run.request = mock<APSResult> { on { date } doReturn 100L }
        observer.observe(run)
        run.request = request
        whenever(checked.rawData()).thenReturn(Any())
        observer.observe(run)
        observer.observe(null)
        verifyNoInteractions(telemetry)
    }

    @Test fun anOrdinaryNoSmbMinuteAddsNoWriterTraffic() {
        whenever(request.smb).thenReturn(0.0)
        whenever(checked.smb).thenReturn(0.0)
        observer.calculation(request, "idle")
        repeat(5) { observer.observe(run) }
        verifyNoInteractions(telemetry)
    }

    @Test fun zeroWaitingCancelledAndStaleResultsAreNotReceipts() {
        val result = mock<PumpEnactResult>()
        run.smbSetByPump = result
        observer.calculation(request,"guard")
        whenever(result.success).thenReturn(true)
        whenever(result.bolusDelivered).thenReturn(.1)
        observer.observe(run)
        run.lastSMBRequest = run.lastAPSRun
        run.lastSMBEnact = run.lastAPSRun - 1
        observer.observe(run)
        run.lastSMBEnact = 110
        whenever(result.queued).thenReturn(true)
        observer.observe(run)
        whenever(result.queued).thenReturn(false)
        whenever(result.cancelled).thenReturn(true)
        observer.observe(run)
        whenever(result.cancelled).thenReturn(false)
        whenever(result.bolusDelivered).thenReturn(0.0)
        observer.observe(run)
        verify(telemetry).record(eq(TherapyEventType.CONSTRAINT), any(), isNull(), eq("guard"))
        verifyNoMoreInteractions(telemetry)
    }
}
