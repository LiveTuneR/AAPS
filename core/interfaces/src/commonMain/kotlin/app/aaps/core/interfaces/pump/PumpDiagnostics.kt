package app.aaps.core.interfaces.pump

import app.aaps.core.data.diagnostics.PumpDiagnosticState
import kotlin.coroutines.cancellation.CancellationException

/** Optional cached status. Implementations must not issue commands, touch storage or start a connection. */
interface PumpDiagnostics {
    fun readOnlyDiagnostics(): PumpDiagnosticState
}

/** Unavailable optional data must not prevent the normal overview or pump record. */
fun PumpDiagnostics.snapshotOrNull(): PumpDiagnosticState? = try {
    readOnlyDiagnostics()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}
