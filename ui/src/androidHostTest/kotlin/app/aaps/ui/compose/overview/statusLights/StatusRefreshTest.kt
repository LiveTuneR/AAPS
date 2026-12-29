package app.aaps.ui.compose.overview.statusLights

import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.ui.compose.icons.IcCannulaChange
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class StatusRefreshTest {

    @Test
    fun `hiding status cancels in-flight work and drops even a late non-cancellable result`() = runTest {
        val period = CannulaPeriod(2L, 0, 100L, PumpType.MEDTRUM_NANO, true)
        val refresh = StatusRefresh(this, { snapshot(period) }) {
            withContext(NonCancellable) { delay(1_000L) }
            "late"
        }
        refresh.request()
        runCurrent()
        refresh.stop()
        advanceTimeBy(1_000L)
        runCurrent()
        assertThat(refresh.uiState.value).isEqualTo(StatusUiState())
    }

    private val initial = CannulaPeriod(1L, 0, 100L, PumpType.MEDTRUM_NANO, true)

    private fun snapshot(period: CannulaPeriod?, age: String = "fresh") = StatusSnapshot(
        StatusUiState(cannulaStatus = StatusItem("Patch", age, icon = IcCannulaChange)), period
    )

    @Test
    fun `a burst during a blocking interval query refreshes age and only runs the latest pending query`() = runTest {
        val finishNew = CompletableDeferred<Unit>()
        var period = initial
        val calls = mutableListOf<Long>()
        val refresh = StatusRefresh(this, { snapshot(period, period.since.toString()) }) { since ->
            calls += since
            if (since == initial.since) {
                withContext(NonCancellable) { delay(1_000L) }
                "obsolete"
            } else {
                finishNew.await()
                "current"
            }
        }
        refresh.request()
        runCurrent()
        repeat(30) {
            period = initial.copy(id = it + 2L, since = 101L + it)
            refresh.request()
            runCurrent()
        }
        assertThat(calls).containsExactly(100L)
        assertThat(refresh.uiState.value.cannulaStatus?.age).isEqualTo("130")
        advanceTimeBy(1_000L)
        runCurrent()
        assertThat(calls).containsExactly(100L, 130L).inOrder()
        assertThat(refresh.uiState.value.cannulaStatus?.level).isNull()
        finishNew.complete(Unit)
        runCurrent()
        assertThat(refresh.uiState.value.cannulaStatus?.level).isEqualTo("current")
    }

    @Test
    fun `an obsolete blocking status read cannot start a usage query or replace a missing event`() = runTest {
        var reads = 0
        val refresh = StatusRefresh(this, {
            if (++reads == 1) {
                withContext(NonCancellable) { delay(1_000L) }
                snapshot(initial, "obsolete")
            } else snapshot(null)
        }) { error("No current cannula change") }
        refresh.request()
        runCurrent()
        repeat(10) { refresh.request() }
        runCurrent()
        assertThat(reads).isEqualTo(1)
        advanceTimeBy(1_000L)
        runCurrent()
        assertThat(reads).isEqualTo(2)
        assertThat(refresh.uiState.value.cannulaStatus?.age).isEqualTo("fresh")
        assertThat(refresh.uiState.value.cannulaStatus?.level).isNull()
    }

    @Test
    fun `a previous amount belongs only to the same event version and pump`() = runTest {
        var period: CannulaPeriod? = initial
        var result = CompletableDeferred<String?>()
        val refresh = StatusRefresh(this, { snapshot(period) }) { result.await() }
        refresh.request()
        runCurrent()
        result.complete("prior")
        runCurrent()
        result = CompletableDeferred()
        refresh.request()
        runCurrent()
        assertThat(refresh.uiState.value.cannulaStatus?.level).isEqualTo("prior")

        for (next in listOf(
            initial.copy(version = 1),
            initial.copy(version = 1, id = 2L),
            initial.copy(version = 1, id = 2L, since = 101L),
            initial.copy(version = 1, id = 2L, since = 101L, pumpType = PumpType.APEX_TRUCARE_III)
        )) {
            period = next
            result = CompletableDeferred()
            refresh.request()
            runCurrent()
            assertThat(refresh.uiState.value.cannulaStatus?.level).isNull()
            result.complete("new")
            runCurrent()
            assertThat(refresh.uiState.value.cannulaStatus?.level).isEqualTo("new")
        }

        result = CompletableDeferred()
        refresh.reset()
        runCurrent()
        assertThat(refresh.uiState.value.cannulaStatus?.level).isNull()
        result.complete("reloaded")
        runCurrent()
        period = null
        refresh.request()
        runCurrent()
        assertThat(refresh.uiState.value.cannulaStatus?.level).isNull()
    }
}
