package app.aaps.core.interfaces.telemetry

/** Read-only compatibility with the two app-private Apex7/8 caches. No settings or pump commands. */
interface LegacyApexRecords {
    fun legacyApexAttempt(): String?
    fun legacyActivityReceipts(): String?
}
