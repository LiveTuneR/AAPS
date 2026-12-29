package app.aaps.implementation.receivers

/** A history burst can deliver hundreds of broadcasts while one overdue schedule is being repaired. */
internal class KeepAliveReschedule {
    private var previousRun = 0L
    private var requestedAt = 0L

    @Synchronized
    fun request(lastRun: Long, elapsed: Long, enqueue: () -> Unit): Boolean {
        if (lastRun == previousRun && elapsed - requestedAt in 0L until 60_000L) return false
        enqueue()
        previousRun = lastRun
        requestedAt = elapsed
        return true
    }
}
