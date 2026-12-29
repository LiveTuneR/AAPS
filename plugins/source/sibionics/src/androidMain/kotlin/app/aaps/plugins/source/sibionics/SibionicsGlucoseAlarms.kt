package app.aaps.plugins.source.sibionics

import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationAction
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.sibionics.keys.SibionicsAlarmBooleanKey
import app.aaps.plugins.source.sibionics.keys.SibionicsAlarmIntKey
import app.aaps.plugins.source.sibionics.keys.SibionicsAlarmLongKey
import java.util.Calendar

/**
 * The low and high glucose alarms of the Sibionics source.
 *
 * The alarm is an URGENT notification with a sound, so it plays like the other AAPS alarms: the
 * volume grows step by step and it sounds in silent mode, as the AAPS alert settings say. Its card
 * in the app and the shade have two buttons: snooze for the default time of this alarm, and choose
 * another time. The plugin screen can snooze each alarm too.
 *
 * An alarm that was silenced without a snooze (a watch, "mute all") comes back with a new reading,
 * but not sooner than [REPEAT_MS], so it does not sound every minute.
 */
internal class SibionicsGlucoseAlarms(
    private val prefs: Preferences,
    private val notifications: NotificationManager,
    /** The text of the alarm for a value in mg/dL, in the user's units. */
    private val alarmText: (SibionicsGlucoseAlarmKind, Double) -> String,
    /** Opens the screen where the user picks a snooze time for this alarm. */
    private val openSnoozeChoice: (SibionicsGlucoseAlarmKind) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val minuteOfDay: (Long) -> Int = ::localMinuteOfDay,
) {

    @Volatile
    private var lastPostedMs = 0L
    private var lastPostedKind: SibionicsGlucoseAlarmKind? = null
    private var newestReadingMs = 0L

    fun settings(): SibionicsGlucoseAlarmSettings = SibionicsGlucoseAlarmSettings(
        lowOn = prefs.get(SibionicsAlarmBooleanKey.LowOn),
        lowMgdl = threshold(SibionicsGlucoseAlarmKind.LOW),
        highOn = prefs.get(SibionicsAlarmBooleanKey.HighOn),
        highMgdl = threshold(SibionicsGlucoseAlarmKind.HIGH),
        scheduleMode = SibionicsAlarmScheduleMode.fromStorage(prefs.get(SibionicsAlarmIntKey.ScheduleMode)),
        fromMinute = prefs.get(SibionicsAlarmIntKey.ScheduleFromMinute),
        toMinute = prefs.get(SibionicsAlarmIntKey.ScheduleToMinute),
    )

    fun snoozes(): SibionicsGlucoseAlarmSnoozes = SibionicsGlucoseAlarmSnoozes(
        lowUntilMs = prefs.get(SibionicsAlarmLongKey.LowSnoozedUntil),
        highUntilMs = prefs.get(SibionicsAlarmLongKey.HighSnoozedUntil),
        allOffUntilMs = prefs.get(SibionicsAlarmLongKey.AllOffUntil),
    )

    /** The default snooze of [kind], in minutes. */
    fun defaultSnoozeMinutes(kind: SibionicsGlucoseAlarmKind): Int = prefs.get(snoozeMinutesKey(kind))

    fun setDefaultSnooze(kind: SibionicsGlucoseAlarmKind, minutes: Int) = prefs.put(snoozeMinutesKey(kind), minutes)

    fun setOn(kind: SibionicsGlucoseAlarmKind, on: Boolean) {
        prefs.put(onKey(kind), on)
        if (!on) notifications.dismiss(idOf(kind))
    }

    /** The threshold of [kind] in mg/dL. */
    fun threshold(kind: SibionicsGlucoseAlarmKind): Int = prefs.get(thresholdKey(kind)).coerceIn(thresholdRangeMgdl(kind))

    fun setThreshold(kind: SibionicsGlucoseAlarmKind, mgdl: Int) {
        prefs.put(thresholdKey(kind), mgdl.coerceIn(thresholdRangeMgdl(kind)))
        dismissAll()
    }

    fun setSchedule(mode: SibionicsAlarmScheduleMode, fromMinute: Int, toMinute: Int) {
        prefs.put(SibionicsAlarmIntKey.ScheduleMode, mode.storageId)
        prefs.put(SibionicsAlarmIntKey.ScheduleFromMinute, fromMinute)
        prefs.put(SibionicsAlarmIntKey.ScheduleToMinute, toMinute)
        dismissAll()
    }

    /** Checks the newest glucose value. [mgdl] is the value AAPS shows, after its calibration. */
    @Synchronized
    fun onGlucose(readingMs: Long, mgdl: Double) {
        val now = clock()
        if (readingMs <= 0L || readingMs < newestReadingMs || !mgdl.isFinite() || mgdl <= 0.0 ||
            now - readingMs !in 0L..SibionicsGlucoseAlarmRules.MAX_READING_AGE_MS) return
        newestReadingMs = readingMs
        val settings = settings()
        val kind = SibionicsGlucoseAlarmRules.kindFor(mgdl, settings)
        SibionicsGlucoseAlarmKind.entries.filter { it != kind }.forEach { notifications.dismiss(idOf(it)) }
        if (kind == null) {
            // Back in range: the next fall out of range sounds at once.
            lastPostedMs = 0L
            return
        }
        if (!SibionicsGlucoseAlarmRules.shouldSound(kind, readingMs, now, minuteOfDay(now), settings, snoozes())) {
            notifications.dismiss(idOf(kind))
            return
        }
        if (notifications.notifications.value.any { it.id == idOf(kind) }) return
        if (lastPostedKind == kind && now - lastPostedMs in 0L until REPEAT_MS) return
        lastPostedKind = kind
        lastPostedMs = now
        val minutes = defaultSnoozeMinutes(kind)
        notifications.post(
            id = idOf(kind),
            text = alarmText(kind, mgdl),
            level = NotificationLevel.URGENT,
            sound = AlarmSound.ALARM,
            actions = listOf(
                NotificationAction(TextRef.AndroidRes(R.string.sibionics_glucose_alarm_snooze, listOf(minutes))) { snooze(kind, minutes) },
                NotificationAction(TextRef.AndroidRes(R.string.sibionics_glucose_alarm_choose)) {
                    notifications.dismiss(idOf(kind))
                    openSnoozeChoice(kind)
                },
            ),
        )
    }

    fun snooze(kind: SibionicsGlucoseAlarmKind, minutes: Int) {
        prefs.put(snoozedUntilKey(kind), clock() + minutes * MINUTE_MS)
        notifications.dismiss(idOf(kind))
    }

    /** Until when [kind] is snoozed, or 0 when it is not. */
    fun snoozedUntil(kind: SibionicsGlucoseAlarmKind): Long = prefs.get(snoozedUntilKey(kind)).takeIf { it > clock() } ?: 0L

    /** Ends the snooze of [kind] now: the next value out of range sounds again. */
    fun unsnooze(kind: SibionicsGlucoseAlarmKind) {
        prefs.put(snoozedUntilKey(kind), 0L)
        lastPostedMs = 0L
    }

    /** Turns all glucose alarms off for [minutes]; 0 turns them on again now. */
    fun allOff(minutes: Int) {
        prefs.put(SibionicsAlarmLongKey.AllOffUntil, if (minutes > 0) clock() + minutes * MINUTE_MS else 0L)
        if (minutes > 0) SibionicsGlucoseAlarmKind.entries.forEach { notifications.dismiss(idOf(it)) }
    }

    /** Until when all alarms are off, or 0 when they are on. */
    fun allOffUntil(): Long = prefs.get(SibionicsAlarmLongKey.AllOffUntil).takeIf { it > clock() } ?: 0L

    /** Called when the user changes a setting: an alarm that no longer applies goes away. */
    fun dismissAll() {
        SibionicsGlucoseAlarmKind.entries.forEach { notifications.dismiss(idOf(it)) }
        lastPostedMs = 0L
    }

    companion object {

        const val REPEAT_MS = 5L * 60L * 1000L
        private const val MINUTE_MS = 60_000L

        fun idOf(kind: SibionicsGlucoseAlarmKind): NotificationId = when (kind) {
            SibionicsGlucoseAlarmKind.LOW  -> NotificationId.SIBIONICS_LOW_GLUCOSE
            SibionicsGlucoseAlarmKind.HIGH -> NotificationId.SIBIONICS_HIGH_GLUCOSE
        }

        fun snoozeMinutesKey(kind: SibionicsGlucoseAlarmKind): SibionicsAlarmIntKey = when (kind) {
            SibionicsGlucoseAlarmKind.LOW  -> SibionicsAlarmIntKey.LowSnoozeMinutes
            SibionicsGlucoseAlarmKind.HIGH -> SibionicsAlarmIntKey.HighSnoozeMinutes
        }

        /** The thresholds the screen offers, in mg/dL. */
        fun thresholdRangeMgdl(kind: SibionicsGlucoseAlarmKind): IntRange = when (kind) {
            SibionicsGlucoseAlarmKind.LOW  -> 40..120
            SibionicsGlucoseAlarmKind.HIGH -> 120..400
        }

        private fun onKey(kind: SibionicsGlucoseAlarmKind): SibionicsAlarmBooleanKey = when (kind) {
            SibionicsGlucoseAlarmKind.LOW  -> SibionicsAlarmBooleanKey.LowOn
            SibionicsGlucoseAlarmKind.HIGH -> SibionicsAlarmBooleanKey.HighOn
        }

        private fun thresholdKey(kind: SibionicsGlucoseAlarmKind): SibionicsAlarmIntKey = when (kind) {
            SibionicsGlucoseAlarmKind.LOW  -> SibionicsAlarmIntKey.LowMgdl
            SibionicsGlucoseAlarmKind.HIGH -> SibionicsAlarmIntKey.HighMgdl
        }

        private fun snoozedUntilKey(kind: SibionicsGlucoseAlarmKind): SibionicsAlarmLongKey = when (kind) {
            SibionicsGlucoseAlarmKind.LOW  -> SibionicsAlarmLongKey.LowSnoozedUntil
            SibionicsGlucoseAlarmKind.HIGH -> SibionicsAlarmLongKey.HighSnoozedUntil
        }

        private fun localMinuteOfDay(ms: Long): Int {
            val calendar = Calendar.getInstance().apply { timeInMillis = ms }
            return calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
        }
    }
}
