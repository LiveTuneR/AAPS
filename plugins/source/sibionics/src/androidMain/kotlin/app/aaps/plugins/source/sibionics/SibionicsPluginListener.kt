package app.aaps.plugins.source.sibionics

import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationManager

/**
 * Plugin-side driver listener. Owns the notification lifecycle: a recovered link clears the
 * signal-lost warning instead of leaving it up until the next app start, expiry is announced
 * once. A late history page or a failed insert cannot report a fresh live reading.
 */
internal class SibionicsPluginListener(
    private val notifications: NotificationManager,
    private val signalLostText: String,
    private val sensorExpiredText: String,
    private val invalidReadingText: String,
    private val log: (String) -> Unit,
    private val onValues: (List<SibionicsBleManager.EmittedReading>, () -> Unit) -> Unit,
    private val onBatteryLevel: (Int) -> Unit,
    private val onSessionStarted: (Long) -> Unit = {},
    private val onLinkState: (SibionicsLinkState) -> Unit = {},
    private val onReadingTime: (Long) -> Unit = {},
    private val onDriverError: (String?) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) : SibionicsBleManager.Listener {

    @Volatile
    var sensorError = false
        private set

    @Volatile
    private var sensorExpired = false

    @Volatile
    private var lastReadingAtMs = 0L

    /** A disconnect alone is a reconnect, not a fault; an error needs a sustained silence. */
    fun hasSustainedSilence(): Boolean =
        lastReadingAtMs > 0L && clock() - lastReadingAtMs > 2L * SibionicsBleManager.STREAMING_TIMEOUT_MS

    override fun onReadings(readings: List<SibionicsBleManager.EmittedReading>) {
        onReadings(readings) {}
    }

    private var epoch = 0L
    private var clearPending = true
    private var signalLost = false
    @Volatile private var closed = false

    @Synchronized
    fun close() {
        closed = true
        epoch++
    }

    override fun onReadings(readings: List<SibionicsBleManager.EmittedReading>, onCommitted: () -> Unit) {
        val token = synchronized(this) {
            if (closed || sensorExpired || readings.isEmpty()) return
            epoch
        }
        val now = clock()
        // The entire page has one durable checkpoint. Do not silently skip a corrupt row.
        if (readings.any { it.sampleMs !in 946_684_800_000L..now || !it.glucoseMgdl.isFinite() || it.glucoseMgdl <= 0f }) {
            onError(invalidReadingText)
            return
        }
        val latest = readings.filter { it.live }.maxOfOrNull { it.sampleMs }
        onValues(readings) {
            onCommitted()
            if (latest != null) confirmLive(token, latest)
        }
    }

    @Synchronized
    private fun confirmLive(token: Long, sampleMs: Long) {
        if (closed || token != epoch || sensorExpired || sampleMs < lastReadingAtMs ||
            clock() - sampleMs !in 0L..SibionicsBleManager.STREAMING_TIMEOUT_MS) return
        if (clearPending) {
            notifications.dismiss(NotificationId.SIBIONICS_SENSOR_ERROR)
            notifications.dismiss(NotificationId.SIBIONICS_SIGNAL_LOST)
            clearPending = false
            signalLost = false
            sensorError = false
            onDriverError(null)
        }
        lastReadingAtMs = sampleMs
        onReadingTime(sampleMs)
        onLinkState(SibionicsLinkState.STREAMING)
    }

    override fun onStatus(status: String) {
        if (closed) return
        log(status)
        // "Streaming" on the radio alone says nothing about the database or the sample age.
        SibionicsLinkState.fromStatus(status)?.takeUnless { it == SibionicsLinkState.STREAMING }?.let(onLinkState)
    }

    override fun onBattery(percent: Int?) {
        if (!closed && percent != null) onBatteryLevel(percent)
    }

    @Synchronized
    override fun onError(message: String) {
        if (closed) return
        epoch++
        clearPending = true
        sensorError = true
        onDriverError(message)
        notifications.post(NotificationId.SIBIONICS_SENSOR_ERROR, message)
    }

    @Synchronized
    override fun onDisconnected() {
        if (closed) return
        epoch++
        clearPending = true
        if (signalLost) return
        signalLost = true
        onLinkState(SibionicsLinkState.LOST)
        notifications.post(NotificationId.SIBIONICS_SIGNAL_LOST, signalLostText)
    }

    @Synchronized
    override fun onSensorExpired() {
        if (closed || sensorExpired) return
        epoch++
        sensorError = true
        sensorExpired = true
        notifications.post(NotificationId.SIBIONICS_SENSOR_EXPIRED, sensorExpiredText)
    }

    override fun onSessionStart(startMs: Long) {
        if (!closed) onSessionStarted(startMs)
    }
}
