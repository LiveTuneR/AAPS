package app.aaps.pump.apex.shadow

import app.aaps.pump.apex.connectivity.commands.pump.PumpObjectModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex

/** Serializes optional work without ever waiting on the service's heartbeat/therapy paths. */
internal class ShadowObserver {
    private val lock = Mutex()
    private val cadence = ShadowCadence()
    private var comparison = ShadowComparison()
    private var totals = ShadowStatus()
    private var journal: ShadowJournal? = null

    fun journal(root: java.io.File, serial: String) = journal ?: ShadowJournal(root, serial).also { journal = it }

    suspend fun observe(
        pulse: Pulse,
        supported: Boolean,
        current: () -> Boolean,
        idle: () -> Boolean,
        request: suspend () -> List<PumpObjectModel>?,
        read: suspend (Long, Long) -> LocalReading,
        save: (Observation) -> Unit,
        show: (ShadowStatus) -> Unit
    ) {
        if (!lock.tryLock()) return
        try {
            if (!current()) return
            if (!supported) {
                show(totals.copy(last = Observation(pulse, Verdict.UNSUPPORTED)))
                return
            }
            if (!cadence.due(pulse.elapsed)) return
            val row = try {
                if (!idle()) Observation(pulse, Verdict.BUSY)
                else {
                    val reply = request()
                    if (!current()) return
                    val days = ShadowFrame.days(reply)
                    if (reply != null || idle()) cadence.received(days != null)
                    when {
                        !idle() -> Observation(pulse, Verdict.BUSY)
                        reply == null -> Observation(pulse, Verdict.UNAVAILABLE)
                        else -> comparison.compare(pulse, days, read)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Observation(pulse, Verdict.ERROR)
            }
            if (!current()) {
                comparison = ShadowComparison()
                return
            }
            totals = totals.plus(row)
            try {
                save(row)
            } catch (_: java.io.IOException) {
                totals = totals.copy(storageError = true)
            } catch (_: IllegalStateException) {
                totals = totals.copy(storageError = true)
            }
            if (current()) show(totals)
        } finally {
            lock.unlock()
        }
    }
}
