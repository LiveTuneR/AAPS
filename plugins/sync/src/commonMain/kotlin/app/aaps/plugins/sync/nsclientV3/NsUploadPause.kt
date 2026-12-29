package app.aaps.plugins.sync.nsclientV3

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * One failed name lookup should not result in a new series of DNS requests for every collection.
 * Only uploads are held. No retry timer is started unless another upload was actually requested.
 * The queue cursor stays on the unsent record. Reconnecting invalidates any queued wake-up.
 */
internal class NsUploadPause(private val clock: TimeSource = TimeSource.Monotonic) {
    private val lock = AapsLock()
    private class Pause(val until: TimeMark, var pending: Boolean = false)
    private var current: Pause? = null

    fun onFailure(cause: Throwable) {
        // Standard JVM resolver errors can be wrapped by the HTTP engine. Do not match on
        // translated exception messages, server error text, timeouts or authentication errors.
        if (generateSequence(cause) { it.cause }.take(5).none {
                it::class.simpleName == "UnknownHostException" || it::class.simpleName == "UnresolvedAddressException"
            }) return
        lock.withLock {
            if (current?.until?.hasNotPassedNow() != true) current = Pause(clock.markNow() + 15.seconds)
        }
    }

    fun blocked(): Boolean = lock.withLock { current?.until?.hasNotPassedNow() == true }

    fun clear() = lock.withLock { current = null }

    fun defer(scope: CoroutineScope, upload: () -> Unit): Boolean {
        val pause = lock.withLock {
            val p = current
            if (p == null || p.until.hasPassedNow()) {
                current = null
                return false
            }
            if (p.pending) return true
            p.pending = true
            p
        }
        scope.launch {
            delay(-pause.until.elapsedNow())
            val due = lock.withLock {
                if (current !== pause) false else {
                    current = null
                    true
                }
            }
            if (due) upload()
        }
        return true
    }
}
