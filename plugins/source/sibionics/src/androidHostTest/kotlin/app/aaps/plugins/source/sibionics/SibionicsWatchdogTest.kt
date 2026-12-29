package app.aaps.plugins.source.sibionics

import android.app.AlarmManager
import android.content.Context
import android.os.SystemClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class SibionicsWatchdogTest {
    @Test
    fun oneWakeUpFollowsLiveReadingsButNeverHistoryOrAStoppedDriver() {
        val ctx = RuntimeEnvironment.getApplication()
        val alarms = shadowOf(ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager)
        val watchdog = SibionicsWatchdog(ctx) {}
        watchdog.start()
        val initial = alarms.scheduledAlarms.single().triggerAtTime
        repeat(12) { watchdog.onLiveReading(10_000L) }
        val deadline = alarms.scheduledAlarms.single().triggerAtTime
        assertTrue(deadline > initial)
        assertEquals(SibionicsBleManager.WATCHDOG_SILENCE_MS - 10_000L, deadline - SystemClock.elapsedRealtime())
        watchdog.onLiveReading(3_600_000L)
        assertEquals(deadline, alarms.scheduledAlarms.single().triggerAtTime)
        watchdog.stop()
        watchdog.onLiveReading(0L)
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }
}
