package app.aaps.ui.compose.overview.statusLights

import app.aaps.core.data.pump.defs.PumpType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class CannulaPeriod(val id: Long, val version: Int, val since: Long, val pumpType: PumpType, val isPatch: Boolean)
internal data class StatusSnapshot(val state: StatusUiState, val period: CannulaPeriod?)

/** Only the overview owns this work. A slow interval read must never hold up the next battery/age display. */
internal class StatusRefresh(
    private val scope: CoroutineScope,
    private val readStatus: suspend () -> StatusSnapshot,
    private val readUsage: suspend (Long) -> String?
) {
    private val state = MutableStateFlow(StatusUiState())
    val uiState = state.asStateFlow()
    val subscribers = state.subscriptionCount

    private val statusRead = Mutex()
    private val usageRead = Mutex()
    private var displayedPeriod: CannulaPeriod? = null
    private var active: Job? = null

    // Owned by viewModelScope on Main. Never schedule an extra read while hidden.
    fun stop() {
        active?.cancel()
        active = null
        displayedPeriod = null
        state.value = StatusUiState()
    }

    fun reset() {
        displayedPeriod = null
        state.value = StatusUiState()
        request()
    }

    fun request() {
        active?.cancel()
        val next = scope.launch(start = CoroutineStart.LAZY) {
            // Blocking database calls can outlive cancellation. Serialize each type of read
            // independently and check cancellation again before either UI publication.
            val (snapshot, period) = statusRead.withLock { readStatus() }
            ensureActive()
            val previous = state.value.cannulaStatus?.level.takeIf { period != null && period == displayedPeriod }
            displayedPeriod = period
            val fast = snapshot.copy(cannulaStatus = snapshot.cannulaStatus?.copy(level = previous))
            state.value = fast
            if (period == null) return@launch
            val usage = usageRead.withLock {
                ensureActive()
                readUsage(period.since)
            }
            ensureActive()
            state.value = fast.copy(cannulaStatus = fast.cannulaStatus?.copy(level = usage))
        }
        active = next
        next.start()
    }
}
