package app.aaps.plugins.source.sibionics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SibionicsGlucoseAlarmRulesTest {

    private val settings = SibionicsGlucoseAlarmSettings(
        lowOn = true,
        lowMgdl = 70,
        highOn = true,
        highMgdl = 180,
        scheduleMode = SibionicsAlarmScheduleMode.OFF,
        fromMinute = 22 * 60,
        toMinute = 7 * 60,
    )
    private val now = 1_000_000_000L
    private val noon = 12 * 60

    @Test
    fun aValueAtOrPastAThresholdIsInThatAlarm() {
        assertEquals(SibionicsGlucoseAlarmKind.LOW, SibionicsGlucoseAlarmRules.kindFor(70.0, settings))
        assertEquals(SibionicsGlucoseAlarmKind.HIGH, SibionicsGlucoseAlarmRules.kindFor(180.0, settings))
        assertNull(SibionicsGlucoseAlarmRules.kindFor(71.0, settings))
        assertNull(SibionicsGlucoseAlarmRules.kindFor(179.0, settings))
    }

    @Test
    fun anAlarmThatIsOffNeverMatches() {
        val off = settings.copy(lowOn = false, highOn = false)
        assertNull(SibionicsGlucoseAlarmRules.kindFor(40.0, off))
        assertNull(SibionicsGlucoseAlarmRules.kindFor(400.0, off))
    }

    @Test
    fun theScheduleGoesOverMidnight() {
        val soundAtNight = settings.copy(scheduleMode = SibionicsAlarmScheduleMode.SOUND_INSIDE)
        assertTrue(SibionicsGlucoseAlarmRules.scheduleAllows(23 * 60 + 30, soundAtNight))
        assertTrue(SibionicsGlucoseAlarmRules.scheduleAllows(6 * 60, soundAtNight))
        assertFalse(SibionicsGlucoseAlarmRules.scheduleAllows(7 * 60, soundAtNight))
        assertFalse(SibionicsGlucoseAlarmRules.scheduleAllows(noon, soundAtNight))

        val quietAtNight = settings.copy(scheduleMode = SibionicsAlarmScheduleMode.QUIET_INSIDE)
        assertFalse(SibionicsGlucoseAlarmRules.scheduleAllows(23 * 60 + 30, quietAtNight))
        assertTrue(SibionicsGlucoseAlarmRules.scheduleAllows(noon, quietAtNight))
    }

    @Test
    fun anIntervalInsideOneDayWorks() {
        val day = settings.copy(scheduleMode = SibionicsAlarmScheduleMode.SOUND_INSIDE, fromMinute = 8 * 60, toMinute = 20 * 60)
        assertTrue(SibionicsGlucoseAlarmRules.scheduleAllows(noon, day))
        assertFalse(SibionicsGlucoseAlarmRules.scheduleAllows(21 * 60, day))
    }

    @Test
    fun withTheScheduleOffAlarmsAlwaysSound() {
        assertTrue(SibionicsGlucoseAlarmRules.scheduleAllows(3 * 60, settings))
    }

    @Test
    fun aSnoozeHoldsOnlyItsOwnAlarmAndOnlyUntilItsEnd() {
        val snoozes = SibionicsGlucoseAlarmSnoozes(lowUntilMs = now + 1)
        assertFalse(SibionicsGlucoseAlarmRules.shouldSound(SibionicsGlucoseAlarmKind.LOW, now, now, noon, settings, snoozes))
        assertTrue(SibionicsGlucoseAlarmRules.shouldSound(SibionicsGlucoseAlarmKind.HIGH, now, now, noon, settings, snoozes))
        assertTrue(SibionicsGlucoseAlarmRules.shouldSound(SibionicsGlucoseAlarmKind.LOW, now + 1, now + 1, noon, settings, snoozes))
    }

    @Test
    fun allOffHoldsBothAlarms() {
        val snoozes = SibionicsGlucoseAlarmSnoozes(allOffUntilMs = now + 60_000L)
        assertFalse(SibionicsGlucoseAlarmRules.shouldSound(SibionicsGlucoseAlarmKind.LOW, now, now, noon, settings, snoozes))
        assertFalse(SibionicsGlucoseAlarmRules.shouldSound(SibionicsGlucoseAlarmKind.HIGH, now, now, noon, settings, snoozes))
    }

    @Test
    fun anOldReadingDoesNotSound() {
        val old = now - SibionicsGlucoseAlarmRules.MAX_READING_AGE_MS - 1
        assertFalse(SibionicsGlucoseAlarmRules.shouldSound(SibionicsGlucoseAlarmKind.LOW, old, now, noon, settings, SibionicsGlucoseAlarmSnoozes()))
    }

    @Test
    fun theScheduleCanSilenceAFreshAlarm() {
        val quietAtNoon = settings.copy(scheduleMode = SibionicsAlarmScheduleMode.QUIET_INSIDE, fromMinute = 11 * 60, toMinute = 13 * 60)
        assertFalse(SibionicsGlucoseAlarmRules.shouldSound(SibionicsGlucoseAlarmKind.LOW, now, now, noon, quietAtNoon, SibionicsGlucoseAlarmSnoozes()))
    }
}
