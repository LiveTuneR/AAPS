package app.aaps.wear.complications

import app.aaps.wear.complications.cwf.CwfComplicationUpdater
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate

/** One request stream per watch-face picture. StateFlow also covers a request arriving
 * between a loop checking for demand and suspending, or before the updater starts. */
internal class ComplicationDemand(private val clockMs: () -> Long = System::currentTimeMillis) {
    private val requests = MutableStateFlow(0L)
    val lastRequestMs: Long get() = requests.value
    val active: Boolean get() = CwfComplicationUpdater.demandActive(lastRequestMs, clockMs())
    @Volatile var onResume: (() -> Unit)? = null

    fun requested() {
        val now = clockMs()
        val previous = requests.getAndUpdate { now }
        if (!CwfComplicationUpdater.demandActive(previous, now)) onResume?.invoke()
    }
    fun clear() { requests.value = 0L }

    suspend fun awaitActive(after: Long = 0L): Long {
        val stamp = lastRequestMs
        if (stamp != after && CwfComplicationUpdater.demandActive(stamp, clockMs())) return stamp
        return requests.first { it != after && CwfComplicationUpdater.demandActive(it, clockMs()) }
    }
}
