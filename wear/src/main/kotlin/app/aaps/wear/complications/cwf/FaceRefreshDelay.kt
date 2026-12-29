package app.aaps.wear.complications.cwf

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One trailing timer per burst. The shortest requested gap wins until that burst is flushed. */
internal class FaceRefreshDelay(private val scope: CoroutineScope, private val refresh: (String) -> Unit) {
    private class Ticket(val reason: String, val quietMs: Long)
    private var waiting: Ticket? = null
    private var timer: Job? = null

    @Synchronized fun request(reason: String, quietMs: Long) {
        require(quietMs > 0)
        val old = waiting
        val ticket = if (old == null || quietMs < old.quietMs) Ticket(reason, quietMs) else Ticket(old.reason, old.quietMs)
        waiting = ticket
        timer?.cancel()
        timer = scope.launch {
            delay(ticket.quietMs)
            synchronized(this@FaceRefreshDelay) {
                if (waiting !== ticket) return@launch
                waiting = null
                timer = null
            }
            refresh(ticket.reason)
        }
    }
}
