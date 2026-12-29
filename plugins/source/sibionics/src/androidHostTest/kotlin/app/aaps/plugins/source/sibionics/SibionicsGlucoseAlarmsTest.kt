package app.aaps.plugins.source.sibionics

import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationAction
import app.aaps.core.interfaces.notifications.NotificationHandle
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.sibionics.keys.SibionicsAlarmBooleanKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SibionicsGlucoseAlarmsTest {

    private class Posted(val id: NotificationId, val level: NotificationLevel, val sound: AlarmSound?, val actions: List<NotificationAction>)

    private class FakeNotifications : NotificationManager {
        val posted = mutableListOf<Posted>()
        val dismissed = mutableListOf<NotificationId>()
        override val notifications: StateFlow<List<AapsNotification>> = MutableStateFlow(emptyList())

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
            posted += Posted(id, level, sound, actions)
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

    private val prefs = FakePreferences()
    private val notifications = FakeNotifications()
    private var now = 1_700_000_000_000L
    private val opened = mutableListOf<SibionicsGlucoseAlarmKind>()
    private val alarms = SibionicsGlucoseAlarms(
        prefs = prefs.prefs,
        notifications = notifications,
        alarmText = { kind, mgdl -> "$kind $mgdl" },
        openSnoozeChoice = { opened += it },
        clock = { now },
        minuteOfDay = { 12 * 60 },
    )

    private fun bothOn() {
        prefs.prefs.put(SibionicsAlarmBooleanKey.LowOn, true)
        prefs.prefs.put(SibionicsAlarmBooleanKey.HighOn, true)
    }

    @Test
    fun anOldFutureOrInvalidReadingCannotDismissAFreshAlarm() {
        bothOn()
        alarms.onGlucose(now, 60.0)
        notifications.dismissed.clear()
        alarms.onGlucose(now - 60_000L, 121.0)
        alarms.onGlucose(now + 60_000L, 121.0)
        alarms.onGlucose(now, Double.NaN)
        assertTrue(notifications.dismissed.isEmpty())
        assertEquals(1, notifications.posted.size)
    }

    @Test
    fun aHighAlarmDoesNotSilenceTheNextLowAlarm() {
        bothOn()
        alarms.onGlucose(now, 240.0)
        now += 60_000L
        alarms.onGlucose(now, 60.0)
        assertEquals(listOf(NotificationId.SIBIONICS_HIGH_GLUCOSE, NotificationId.SIBIONICS_LOW_GLUCOSE),
            notifications.posted.map { it.id })
    }

    @Test
    fun theAlarmsAreOffUntilTheUserTurnsThemOn() {
        alarms.onGlucose(now, 40.0)
        alarms.onGlucose(now, 400.0)
        assertTrue(notifications.posted.isEmpty())
    }

    @Test
    fun aLowValueSoundsAnUrgentAlarmWithTwoButtons() {
        bothOn()
        alarms.onGlucose(now, 60.0)
        val alarm = notifications.posted.single()
        assertEquals(NotificationId.SIBIONICS_LOW_GLUCOSE, alarm.id)
        assertEquals(NotificationLevel.URGENT, alarm.level)
        assertEquals(AlarmSound.ALARM, alarm.sound)
        assertEquals(2, alarm.actions.size)
    }

    @Test
    fun theSnoozeButtonHoldsTheAlarmForItsDefaultTime() {
        bothOn()
        alarms.onGlucose(now, 60.0)
        notifications.posted.single().actions[0].action()
        now += 14 * 60_000L
        alarms.onGlucose(now, 60.0)
        assertEquals(1, notifications.posted.size)
        now += 2 * 60_000L
        alarms.onGlucose(now, 60.0)
        assertEquals(2, notifications.posted.size)
    }

    @Test
    fun theChooseButtonOpensTheSnoozeWindow() {
        bothOn()
        alarms.onGlucose(now, 250.0)
        notifications.posted.single().actions[1].action()
        assertEquals(listOf(SibionicsGlucoseAlarmKind.HIGH), opened)
    }

    @Test
    fun anAlarmSilencedWithoutSnoozeComesBackAfterFiveMinutes() {
        bothOn()
        alarms.onGlucose(now, 60.0)
        now += 4 * 60_000L
        alarms.onGlucose(now, 60.0)
        assertEquals(1, notifications.posted.size)
        now += 60_000L
        alarms.onGlucose(now, 60.0)
        assertEquals(2, notifications.posted.size)
    }

    @Test
    fun aValueBackInRangeClearsTheAlarmAndTheNextFallSoundsAtOnce() {
        bothOn()
        alarms.onGlucose(now, 60.0)
        now += 60_000L
        alarms.onGlucose(now, 100.0)
        assertTrue(notifications.dismissed.contains(NotificationId.SIBIONICS_LOW_GLUCOSE))
        now += 60_000L
        alarms.onGlucose(now, 60.0)
        assertEquals(2, notifications.posted.size)
    }

    @Test
    fun allOffHoldsEveryAlarmUntilItEnds() {
        bothOn()
        alarms.allOff(30)
        alarms.onGlucose(now, 60.0)
        alarms.onGlucose(now, 300.0)
        assertTrue(notifications.posted.isEmpty())
        now += 31 * 60_000L
        alarms.onGlucose(now, 60.0)
        assertEquals(1, notifications.posted.size)
    }

    @Test
    fun turningAllOnAgainEndsAllOff() {
        bothOn()
        alarms.allOff(30)
        alarms.allOff(0)
        assertEquals(0L, alarms.allOffUntil())
        alarms.onGlucose(now, 60.0)
        assertEquals(1, notifications.posted.size)
    }

    @Test
    fun eachAlarmHasItsOwnSnoozeTime() {
        bothOn()
        alarms.setDefaultSnooze(SibionicsGlucoseAlarmKind.HIGH, 90)
        assertEquals(15, alarms.defaultSnoozeMinutes(SibionicsGlucoseAlarmKind.LOW))
        assertEquals(90, alarms.defaultSnoozeMinutes(SibionicsGlucoseAlarmKind.HIGH))
    }

    @Test
    fun aSnoozeFromTheScreenHoldsOnlyThatAlarmAndShowsItsEnd() {
        bothOn()
        alarms.snooze(SibionicsGlucoseAlarmKind.LOW, 30)
        assertEquals(now + 30 * 60_000L, alarms.snoozedUntil(SibionicsGlucoseAlarmKind.LOW))
        assertEquals(0L, alarms.snoozedUntil(SibionicsGlucoseAlarmKind.HIGH))
        alarms.onGlucose(now, 60.0)
        assertTrue(notifications.posted.isEmpty())
        alarms.onGlucose(now, 300.0)
        assertEquals(NotificationId.SIBIONICS_HIGH_GLUCOSE, notifications.posted.single().id)
    }

    @Test
    fun turningASnoozedAlarmOnLetsItSoundAtOnce() {
        bothOn()
        alarms.onGlucose(now, 60.0)
        notifications.posted.single().actions[0].action()
        now += 60_000L
        alarms.unsnooze(SibionicsGlucoseAlarmKind.LOW)
        assertEquals(0L, alarms.snoozedUntil(SibionicsGlucoseAlarmKind.LOW))
        alarms.onGlucose(now, 60.0)
        assertEquals(2, notifications.posted.size)
    }

    @Test
    fun anEndedSnoozeShowsAsNone() {
        alarms.snooze(SibionicsGlucoseAlarmKind.HIGH, 15)
        now += 16 * 60_000L
        assertEquals(0L, alarms.snoozedUntil(SibionicsGlucoseAlarmKind.HIGH))
    }

    @Test
    fun aThresholdOutsideTheRangeIsHeldInside() {
        alarms.setThreshold(SibionicsGlucoseAlarmKind.LOW, 10)
        assertEquals(40, alarms.threshold(SibionicsGlucoseAlarmKind.LOW))
    }
}
