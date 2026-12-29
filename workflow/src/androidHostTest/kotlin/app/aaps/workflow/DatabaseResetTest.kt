package app.aaps.workflow

import app.aaps.core.interfaces.workflow.CalculationWorkflow.Companion.HISTORY_CALCULATION
import app.aaps.core.interfaces.workflow.CalculationWorkflow.Companion.MAIN_CALCULATION
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import kotlin.time.Duration.Companion.seconds

class DatabaseResetTest : TestBase() {
    private val executor = mock<CalculationExecutor>()
    private fun workflow() = CalculationWorkflowImpl(aapsLogger, mock(), WorkflowChainData(aapsLogger), executor, mock()) { mock() }

    @Test fun allStartsWaitForResetAndSecondResetIsRejected() = runTest {
        val sut = workflow()
        whenever(executor.awaitAllIdle(10.seconds)).thenReturn(true)
        val release = CompletableDeferred<Unit>()
        val reset = async(start = CoroutineStart.UNDISPATCHED) {
            sut.withIdleForDatabaseReset(10.seconds) { release.await() }
        }
        try {
            assertThat(sut.withIdleForDatabaseReset(10.seconds) { error("second reset") }).isFalse()
            listOf(MAIN_CALCULATION, HISTORY_CALCULATION).forEach { job ->
                async { sut.runCalculation(job, mock(), mock(), mock(), mock(), "test", 42, true, false) }
            }
            async { sut.runOnReceivedPredictions(mock()) }
            testScheduler.runCurrent()
            verify(executor).awaitAllIdle(10.seconds)
            verifyNoMoreInteractions(executor)
        } finally {
            release.complete(Unit)
        }
        assertThat(reset.await()).isTrue()
        testScheduler.runCurrent()
        verify(executor).start(eq(MAIN_CALCULATION), any(), eq(true), any())
        verify(executor).start(eq(HISTORY_CALCULATION), any(), eq(false), any())
        verify(executor).startPostOnly(any(), any())
    }

    @Test fun busyCancelledAndThrowingResetsReleaseTheStartMutex() = runTest {
        val sut = workflow()
        whenever(executor.awaitAllIdle(10.seconds)).thenReturn(false, true)
        assertThat(sut.withIdleForDatabaseReset(10.seconds) { error("not idle") }).isFalse()
        val reset = async(start = CoroutineStart.UNDISPATCHED) {
            sut.withIdleForDatabaseReset(10.seconds) { awaitCancellation() }
        }
        reset.cancelAndJoin()
        val failure = runCatching { sut.withIdleForDatabaseReset(10.seconds) { error("storage") } }.exceptionOrNull()
        assertThat(failure?.message).isEqualTo("storage")
        assertThat(sut.withIdleForDatabaseReset(10.seconds) {}).isTrue()
    }
}
