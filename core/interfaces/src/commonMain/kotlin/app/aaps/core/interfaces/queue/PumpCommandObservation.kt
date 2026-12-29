package app.aaps.core.interfaces.queue

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** A passive clock for the overview. No command object, arguments, deadlines or retries. */
class PumpCommandObservation(private val clock: TimeSource = TimeSource.Monotonic) {
    class Attempt(val started: TimeMark)
    private val current = MutableStateFlow<Attempt?>(null)
    val state = current.asStateFlow()

    fun started(): Attempt = Attempt(clock.markNow()).also { current.value = it }
    fun finished(attempt: Attempt) { current.compareAndSet(attempt, null) }

    companion object { val phone = PumpCommandObservation() }
}
