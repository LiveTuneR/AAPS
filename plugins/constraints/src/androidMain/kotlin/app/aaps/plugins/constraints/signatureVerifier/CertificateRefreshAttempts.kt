package app.aaps.plugins.constraints.signatureVerifier

/** Debounce only network attempts. The persistent success timestamp belongs to the verifier. */
internal class CertificateRefreshAttempts {
    private var running = false
    private var completedAt: Long? = null

    @Synchronized fun ready(now: Long): Boolean =
        !running && completedAt?.let { now - it in 0L until 60_000L } != true

    @Synchronized fun begin(now: Long): Boolean {
        if (!ready(now)) return false
        running = true
        return true
    }

    @Synchronized fun finish(now: Long) {
        running = false
        completedAt = now
    }
}
