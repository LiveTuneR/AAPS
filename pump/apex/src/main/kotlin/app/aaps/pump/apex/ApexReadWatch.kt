package app.aaps.pump.apex

import app.aaps.core.interfaces.notifications.NotificationHandle

/** Only complete status reads count. Command traffic can continue on an otherwise silent link. */
internal class ApexReadWatch(
    private val timeoutMs: Long,
    private val notifyStale: () -> NotificationHandle,
    private val dismiss: (NotificationHandle) -> Unit
) {
    private var generation: Long? = null
    private var atMs = 0L
    private var card: NotificationHandle? = null

    @Synchronized
    fun received(link: Long, elapsedMs: Long) {
        generation = link
        atMs = elapsedMs
        card?.let(dismiss)
        card = null
    }

    @Synchronized
    fun recent(link: Long, elapsedMs: Long): Boolean =
        generation == link && elapsedMs - atMs in 0L until 25_000L

    @Synchronized
    fun check(snapshot: ApexCommDirector.DiagnosticSnapshot, elapsedMs: Long) {
        if (snapshot.state != "Ready" || !snapshot.desiredConnection || card != null) return
        val age = if (generation == snapshot.generation) elapsedMs - atMs else snapshot.stateAgeMs
        if (age >= timeoutMs) card = notifyStale()
    }

    @Synchronized
    fun reset() {
        generation = null
        card?.let(dismiss)
        card = null
    }
}
