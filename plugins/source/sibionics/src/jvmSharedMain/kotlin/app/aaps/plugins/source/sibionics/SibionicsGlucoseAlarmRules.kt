package app.aaps.plugins.source.sibionics

/** The two glucose alarms of the Sibionics source. */
enum class SibionicsGlucoseAlarmKind { LOW, HIGH }

/**
 * When the schedule lets the alarms sound. [OFF]: always. [SOUND_INSIDE]: only between the two
 * times. [QUIET_INSIDE]: never between the two times.
 */
enum class SibionicsAlarmScheduleMode(val storageId: Int) {
    OFF(0),
    SOUND_INSIDE(1),
    QUIET_INSIDE(2);

    companion object {

        fun fromStorage(id: Int): SibionicsAlarmScheduleMode = entries.firstOrNull { it.storageId == id } ?: OFF
    }
}

/** What the user set for the glucose alarms. Glucose is in mg/dL, times are minutes of the day. */
data class SibionicsGlucoseAlarmSettings(
    val lowOn: Boolean,
    val lowMgdl: Int,
    val highOn: Boolean,
    val highMgdl: Int,
    val scheduleMode: SibionicsAlarmScheduleMode,
    val fromMinute: Int,
    val toMinute: Int,
)

/** Until when each alarm is snoozed, and until when all alarms are off. 0 is "not snoozed". */
data class SibionicsGlucoseAlarmSnoozes(
    val lowUntilMs: Long = 0L,
    val highUntilMs: Long = 0L,
    val allOffUntilMs: Long = 0L,
)

/** Decides if a glucose value must sound an alarm. No Android here, so it is tested on the JVM. */
object SibionicsGlucoseAlarmRules {

    /** A reading older than this is history the sensor sends late; it does not sound. */
    const val MAX_READING_AGE_MS = 10L * 60L * 1000L

    /** The alarm a value is in, or null when it is in range or that alarm is off. */
    fun kindFor(mgdl: Double, settings: SibionicsGlucoseAlarmSettings): SibionicsGlucoseAlarmKind? = when {
        settings.lowOn && mgdl <= settings.lowMgdl   -> SibionicsGlucoseAlarmKind.LOW
        settings.highOn && mgdl >= settings.highMgdl -> SibionicsGlucoseAlarmKind.HIGH
        else                                         -> null
    }

    /**
     * True when the schedule lets alarms sound at [minuteOfDay]. The interval can go over midnight:
     * 22:00 to 07:00 holds 23:30 and 06:00. When the two times are equal the interval is empty.
     */
    fun scheduleAllows(minuteOfDay: Int, settings: SibionicsGlucoseAlarmSettings): Boolean {
        val inside = inInterval(minuteOfDay, settings.fromMinute, settings.toMinute)
        return when (settings.scheduleMode) {
            SibionicsAlarmScheduleMode.OFF          -> true
            SibionicsAlarmScheduleMode.SOUND_INSIDE -> inside
            SibionicsAlarmScheduleMode.QUIET_INSIDE -> !inside
        }
    }

    /** True when [kind] must sound now: the reading is fresh, nothing snoozes it, the schedule allows it. */
    fun shouldSound(
        kind: SibionicsGlucoseAlarmKind,
        readingMs: Long,
        nowMs: Long,
        minuteOfDay: Int,
        settings: SibionicsGlucoseAlarmSettings,
        snoozes: SibionicsGlucoseAlarmSnoozes,
    ): Boolean {
        if (nowMs - readingMs > MAX_READING_AGE_MS) return false
        if (nowMs < snoozes.allOffUntilMs) return false
        val snoozedUntil = when (kind) {
            SibionicsGlucoseAlarmKind.LOW  -> snoozes.lowUntilMs
            SibionicsGlucoseAlarmKind.HIGH -> snoozes.highUntilMs
        }
        if (nowMs < snoozedUntil) return false
        return scheduleAllows(minuteOfDay, settings)
    }

    private fun inInterval(minute: Int, from: Int, to: Int): Boolean = when {
        from == to -> false
        from < to  -> minute in from until to
        else       -> minute >= from || minute < to
    }
}
