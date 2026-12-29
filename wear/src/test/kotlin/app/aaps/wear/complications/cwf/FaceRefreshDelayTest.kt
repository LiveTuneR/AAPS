package app.aaps.wear.complications.cwf

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FaceRefreshDelayTest {
    @Test fun thereIsNoPollingWhenTheWatchIsIdleAndFourDataWritesProduceOneRefresh() = runTest {
        val calls = mutableListOf<String>()
        val gate = FaceRefreshDelay(this, calls::add)
        advanceUntilIdle()
        assertThat(testScheduler.currentTime).isEqualTo(0L)
        repeat(4) {
            gate.request("data", 5000)
            advanceTimeBy(1000)
        }
        advanceTimeBy(3999)
        assertThat(calls).isEmpty()
        advanceUntilIdle()
        assertThat(testScheduler.currentTime).isEqualTo(8000L)
        assertThat(calls).containsExactly("data")
    }

    @Test fun livePreferenceEditsTakePriorityAndTheNextBurstUsesItsOwnDelay() = runTest {
        val calls = mutableListOf<String>()
        val gate = FaceRefreshDelay(this, calls::add)
        gate.request("data", 5000)
        advanceTimeBy(500)
        gate.request("edit", 1000)
        advanceTimeBy(700)
        gate.request("data", 5000)
        advanceTimeBy(999)
        runCurrent()
        assertThat(calls).isEmpty()
        advanceTimeBy(1)
        runCurrent()
        assertThat(calls).containsExactly("edit")
        gate.request("data", 5000)
        advanceUntilIdle()
        assertThat(testScheduler.currentTime).isEqualTo(7200L)
        assertThat(calls).containsExactly("edit","data").inOrder()
    }

    @Test fun stoppingTheOwnerCancelsTheOutstandingTimer() = runTest {
        val scope = CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
        val gate = FaceRefreshDelay(scope) { error("render after cancellation") }
        gate.request("data",5000)
        runCurrent()
        scope.cancel()
        advanceUntilIdle()
    }
}
