package app.aaps.core.data.diagnostics

/** Snapshot shared by the overview and support telemetry. No identifiers, doses, commands or free text. */
data class PumpDiagnosticState(
    val linkState: Link,
    val queuedCommands: Int,
    val pendingAgeMs: Long?,
    val progressAgeMs: Long?,
    val firmware: Version?,
    val protocol: Version?,
    val bolusReconciliationRequired: Boolean
) {
    enum class Link { STOPPED, DISCONNECTED, CONNECTING, HANDSHAKING, READY, INCOMPATIBLE, BACKOFF }

    data class Version(val major: Int, val minor: Int) {
        override fun toString(): String = "$major.$minor"
    }
}
