package app.aaps.plugins.sync.wear.wearintegration

/**
 * One successful graph per peer. SingleBg.equals does not compare the glucose or trend,
 * so only byte-identical history can be skipped. No other messages pass through this gate.
 */
internal class WearGraphDelivery {
    private var latest: Attempt? = null
    internal class Attempt(val node: String, val body: String, val at: Long) {
        var accepted = false
    }

    @Synchronized fun begin(node: String, body: String, at: Long, routine: Boolean): Attempt? {
        val prior = latest
        if (routine && prior != null && prior.accepted && prior.node == node &&
            at - prior.at in 0L until 45_000L && body == prior.body) return null
        return Attempt(node, body, at).also { latest = it }
    }

    @Synchronized fun complete(attempt: Attempt, accepted: Boolean) {
        if (latest === attempt) attempt.accepted = accepted
    }

    @Synchronized fun reset() { latest = null }
}
