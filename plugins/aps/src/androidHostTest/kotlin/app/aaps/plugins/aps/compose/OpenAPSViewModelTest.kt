package app.aaps.plugins.aps.compose

import app.aaps.core.interfaces.aps.APS
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.plugins.aps.events.EventOpenAPSUpdateGui
import app.aaps.plugins.aps.events.EventResetOpenAPSGui
import app.aaps.shared.tests.generatedTextResolver
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

internal class OpenAPSViewModelTest {

    @Mock private lateinit var apsPlugin: APS
    @Mock private lateinit var rxBus: RxBus
    @Mock private lateinit var dateUtil: DateUtil

    private val updateGuiFlow = MutableSharedFlow<EventOpenAPSUpdateGui>()
    private val resetGuiFlow = MutableSharedFlow<EventResetOpenAPSGui>()

    @BeforeEach
    fun setUp() {
        MockitoAnnotations.openMocks(this)
        whenever(apsPlugin.publishedRun).thenReturn(APS.PublishedRun())
        whenever(rxBus.toFlow(EventOpenAPSUpdateGui::class)).thenReturn(updateGuiFlow)
        whenever(rxBus.toFlow(EventResetOpenAPSGui::class)).thenReturn(resetGuiFlow)
    }

    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @AfterEach
    fun stopCollectors() = scope.cancel()

    private fun viewModel(canCalculate: Boolean = true) =
        OpenAPSViewModel(apsPlugin, rxBus, generatedTextResolver(), dateUtil, scope, canCalculate)

    @Test
    fun uiState_showsNotAvailable_whenNoApsResult() {
        val sut = viewModel()

        assertThat(sut.uiState.value.statusMessage).isEqualTo("Not available")
        assertThat(sut.uiState.value.sections).isEmpty()
    }

    @Test
    fun aClientOrDisabledPluginOnlyRefreshesItsDisplay() = runTest {
        whenever(apsPlugin.isEnabled()).thenReturn(true)
        val client = viewModel(canCalculate = false)
        client.onRefresh()
        assertThat(client.uiState.value.isRefreshing).isFalse()
        whenever(apsPlugin.isEnabled()).thenReturn(false)
        val disabled = viewModel()
        disabled.onRefresh()
        assertThat(disabled.uiState.value.isRefreshing).isFalse()
        verify(apsPlugin, never()).invoke("OpenAPS pull-to-refresh", false)
    }

    @Test
    fun onlyOneRefreshRunsAndTheSpinnerStopsEvenWithoutAnEvent() = runTest {
        val finish = CompletableDeferred<Unit>()
        whenever(apsPlugin.isEnabled()).thenReturn(true)
        whenever(apsPlugin.invoke("OpenAPS pull-to-refresh", false)) doSuspendableAnswer { finish.await() }
        val sut = viewModel()
        sut.onRefresh()
        sut.onRefresh()
        assertThat(sut.uiState.value.isRefreshing).isTrue()
        finish.complete(Unit)
        assertThat(sut.uiState.value.isRefreshing).isFalse()
        verify(apsPlugin).invoke("OpenAPS pull-to-refresh", false)
    }

    @Test
    fun aRefreshErrorLeavesNoStaleResultOrSpinner() = runTest {
        whenever(apsPlugin.isEnabled()).thenReturn(true)
        whenever(apsPlugin.invoke("OpenAPS pull-to-refresh", false)).thenThrow(IllegalStateException())
        val sut = viewModel()
        sut.onRefresh()
        assertThat(sut.uiState.value.isRefreshing).isFalse()
        assertThat(sut.uiState.value.statusMessage).isEqualTo("Error")
        assertThat(sut.uiState.value.sections).isEmpty()
    }
}
