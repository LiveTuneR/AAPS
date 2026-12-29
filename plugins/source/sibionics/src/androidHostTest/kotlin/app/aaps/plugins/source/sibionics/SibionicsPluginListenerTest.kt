package app.aaps.plugins.source.sibionics

import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationAction
import app.aaps.core.interfaces.notifications.NotificationHandle
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.keys.interfaces.TextRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SibionicsPluginListenerTest {

    private class FakeNotifications : NotificationManager {
        val posted = mutableListOf<Pair<NotificationId, String>>()
        val dismissed = mutableListOf<NotificationId>()
        val actionLists = mutableListOf<List<NotificationAction>>()
        override val notifications: StateFlow<List<AapsNotification>> =
            MutableStateFlow(emptyList())

        override fun cleanUp() = Unit

        override fun post(
            id: NotificationId,
            text: String,
            level: NotificationLevel,
            validMinutes: Int,
            sound: AlarmSound?,
            actions: List<NotificationAction>,
            validityCheck: (() -> Boolean)?,
        ): NotificationHandle {
            posted += id to text
            actionLists += actions
            return NotificationHandle(posted.size)
        }

        override fun post(
            id: NotificationId,
            text: String,
            level: NotificationLevel,
            date: Long,
            validTo: Long,
            sound: AlarmSound?,
            actions: List<NotificationAction>,
            validityCheck: (() -> Boolean)?,
        ): NotificationHandle = post(id, text, level, 0, sound, actions, validityCheck)

        override fun post(
            id: NotificationId,
            textRef: TextRef,
            level: NotificationLevel,
            validMinutes: Int,
            date: Long,
            validTo: Long,
            sound: AlarmSound?,
            actions: List<NotificationAction>,
            validityCheck: (() -> Boolean)?,
        ): NotificationHandle = post(id, textRef.toString(), level, validMinutes, sound, actions, validityCheck)

        override fun dismiss(id: NotificationId) {
            dismissed += id
        }

        override fun dismiss(handle: NotificationHandle) = Unit

        override fun muteAllAlarms() = Unit
    }

    private val notifications = FakeNotifications()
    private val delivered = mutableListOf<List<SibionicsBleManager.EmittedReading>>()
    private var now = 1_700_000_000_000L

    private val readingTimes = mutableListOf<Long>()
    private val pending = mutableListOf<() -> Unit>()
    private fun sample(time: Long = now, live: Boolean = true) =
        SibionicsBleManager.EmittedReading(time, 123.4f, 98.7f, 34f, 0f, 2, live)

    private fun listener(immediate: Boolean = true) = SibionicsPluginListener(
        notifications = notifications,
        signalLostText = "signal lost",
        sensorExpiredText = "expired",
        invalidReadingText = "invalid",
        log = {},
        onValues = { readings, done ->
            delivered += readings
            if (immediate) done() else pending += done
        },
        onReadingTime = { readingTimes += it },
        onBatteryLevel = {},
        onDriverError = { driverErrors += it },
        clock = { now },
    )

    private val driverErrors = mutableListOf<String?>()

    @Test
    fun aDriverErrorIsReportedAndTheNextReadingClearsIt() {
        val l = listener()
        l.onError("Sibionics write failed")
        assertEquals(listOf<String?>("Sibionics write failed"), driverErrors)
        l.onReadings(emptyList())
        assertTrue(l.sensorError)
        l.onReadings(listOf(sample()))
        assertEquals(listOf("Sibionics write failed", null), driverErrors)
    }

    @Test
    fun readingsDismissTheSignalLostNotification() {
        val l = listener()
        l.onDisconnected()
        assertFalse(l.sensorError)

        l.onReadings(listOf(sample()))

        assertEquals(listOf(NotificationId.SIBIONICS_SENSOR_ERROR, NotificationId.SIBIONICS_SIGNAL_LOST), notifications.dismissed)
        assertEquals(1, delivered.size)
        assertFalse(l.sensorError)
    }

    @Test
    fun aDisconnectBecomesAnErrorOnlyAfterSustainedSilence() {
        val l = listener()
        l.onReadings(listOf(sample()))
        l.onDisconnected()

        assertFalse(l.sensorError)
        assertFalse(l.hasSustainedSilence())

        now += 2L * SibionicsBleManager.STREAMING_TIMEOUT_MS + 1L

        assertTrue(l.hasSustainedSilence())
    }

    @Test
    fun aLateAcknowledgementCannotClearANewerDisconnectOrAnotherError() {
        val l = listener(immediate = false)
        l.onReadings(listOf(sample()))
        l.onDisconnected()
        l.onError("newer")
        pending.single()()
        assertTrue(l.sensorError)
        assertTrue(notifications.dismissed.isEmpty())
        assertTrue(readingTimes.isEmpty())
    }

    @Test
    fun historyCanCommitButOnlyFreshDurableDataEndsTheWarning() {
        val l = listener(immediate = false)
        l.onDisconnected()
        l.onError("link")
        var saved = 0
        l.onReadings(listOf(sample(now - 60_000, false))) { saved++ }
        pending.last()()
        l.onReadings(listOf(sample(now - 600_000))) { saved++ }
        pending.last()()
        assertEquals(2, saved)
        assertTrue(l.sensorError)
        assertTrue(notifications.dismissed.isEmpty())
        l.onReadings(listOf(sample(now - 30_000))) { saved++ }
        assertTrue(l.sensorError)
        pending.last()()
        assertEquals(3, saved)
        assertFalse(l.sensorError)
        assertEquals(listOf(now - 30_000), readingTimes)
        assertEquals(2, notifications.dismissed.size)
    }

    @Test
    fun invalidFutureAndNonFiniteSamplesCannotAdvanceTheCheckpoint() {
        val l = listener()
        var saved = 0
        l.onReadings(listOf(sample(now + 600_000))) { saved++ }
        l.onReadings(listOf(sample().copy(glucoseMgdl = Float.NaN))) { saved++ }
        assertEquals(0, saved)
        assertTrue(delivered.isEmpty())
        assertTrue(readingTimes.isEmpty())
    }

    @Test
    fun healthyMinutesDoNotRepeatedlyDismissUnchangedWarnings() {
        val l = listener()
        repeat(12) {
            l.onReadings(listOf(sample()))
            now += 60_000
        }
        assertEquals(2, notifications.dismissed.size)
        assertEquals(12, readingTimes.size)
    }

    @Test
    fun disconnectPostsSignalLostWithTheConfiguredText() {
        listener().onDisconnected()
        assertEquals(listOf(NotificationId.SIBIONICS_SIGNAL_LOST to "signal lost"), notifications.posted)
    }

    @Test
    fun errorPostsSensorErrorWithTheMessage() {
        listener().onError("write rejected")
        assertEquals(listOf(NotificationId.SIBIONICS_SENSOR_ERROR to "write rejected"), notifications.posted)
    }

    @Test
    fun expiryIsPostedOnlyOnce() {
        val l = listener()
        l.onSensorExpired()
        l.onSensorExpired()

        assertEquals(listOf(NotificationId.SIBIONICS_SENSOR_EXPIRED to "expired"), notifications.posted)
    }

    @Test
    fun anExpiredOrClosedSessionCannotReportRecovery() {
        val l = listener(immediate = false)
        l.onReadings(listOf(sample()))
        l.onSensorExpired()
        pending.single()()
        l.onReadings(listOf(sample()))
        assertTrue(l.sensorError)
        assertEquals(1, delivered.size)
        assertTrue(readingTimes.isEmpty())
        assertTrue(notifications.dismissed.isEmpty())
        assertTrue(notifications.actionLists.all { it.isEmpty() })
        l.close()
        l.onDisconnected()
        assertEquals(1, notifications.posted.size)
    }
}
