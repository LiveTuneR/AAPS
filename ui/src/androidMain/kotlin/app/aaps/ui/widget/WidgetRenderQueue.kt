package app.aaps.ui.widget

import app.aaps.core.data.diagnostics.EnergyRuntimeCounters
import kotlinx.coroutines.channels.Channel

/** Every render re-reads current state for all widgets. Only one follow-up can be useful. */
internal class WidgetRenderQueue {
    private val pending = Channel<String>(Channel.CONFLATED,
        onUndeliveredElement = { EnergyRuntimeCounters.add("widget.coalesced") })

    fun request(reason: String) {
        pending.trySend(reason)
    }

    suspend fun renderEach(render: suspend (String) -> Unit) {
        for (request in pending) render(request)
    }
}
