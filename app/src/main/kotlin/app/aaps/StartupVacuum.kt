package app.aaps

/** A conservative preflight only. Keep the existing crash marker and SQLite error handling. */
internal fun startupVacuumFits(dbBytes: Long, available: Long, threshold: Long, lowMemory: Boolean): Boolean =
    !lowMemory && dbBytes > 0 && threshold >= 0 && available > threshold && dbBytes < available - threshold
