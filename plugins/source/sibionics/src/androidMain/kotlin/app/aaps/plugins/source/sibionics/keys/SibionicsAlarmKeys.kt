package app.aaps.plugins.source.sibionics.keys

import app.aaps.core.keys.interfaces.BooleanNonPreferenceKey
import app.aaps.core.keys.interfaces.IntNonPreferenceKey
import app.aaps.core.keys.interfaces.LongNonPreferenceKey

/** The glucose alarms are off until the user turns them on, so an update does not start to sound. */
enum class SibionicsAlarmBooleanKey(
    override val key: String,
    override val defaultValue: Boolean,
) : BooleanNonPreferenceKey {

    LowOn("sibionics_alarm_low_on", false),
    HighOn("sibionics_alarm_high_on", false),
}

/** Glucose in mg/dL, snooze in minutes, schedule times in minutes of the day. */
enum class SibionicsAlarmIntKey(
    override val key: String,
    override val defaultValue: Int,
) : IntNonPreferenceKey {

    LowMgdl("sibionics_alarm_low_mgdl", 70),
    HighMgdl("sibionics_alarm_high_mgdl", 180),
    LowSnoozeMinutes("sibionics_alarm_low_snooze_minutes", 15),
    HighSnoozeMinutes("sibionics_alarm_high_snooze_minutes", 60),
    ScheduleMode("sibionics_alarm_schedule_mode", 0),
    ScheduleFromMinute("sibionics_alarm_schedule_from", 22 * 60),
    ScheduleToMinute("sibionics_alarm_schedule_to", 7 * 60),
}

/** Moments, not settings: they are not exported, so an import never brings back an old snooze. */
enum class SibionicsAlarmLongKey(
    override val key: String,
    override val defaultValue: Long = 0L,
    override val exportable: Boolean = false,
) : LongNonPreferenceKey {

    LowSnoozedUntil("sibionics_alarm_low_snoozed_until"),
    HighSnoozedUntil("sibionics_alarm_high_snoozed_until"),
    AllOffUntil("sibionics_alarm_all_off_until"),
}
