package app.aaps.core.interfaces.rx.events

data class EventAutosensCalculationFinished(val triggeredByNewBG: Boolean, val cache: Cache? = null) : EventLoop() {
    data class Cache(val hits: Int, val misses: Int, val calculationMs: Long, val bucket: Long?)
}
