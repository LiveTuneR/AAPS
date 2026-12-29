package app.aaps.plugins.source.sibionics

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock

/**
 * Wakes the driver every few minutes to check that the sensor still talks.
 *
 * The timers of the driver stand still while the phone sleeps, so a lost link could wait for a
 * long time. An Android alarm also fires in sleep. Juggluco wakes its recovery by an alarm for
 * the same reason (GattRecoveryAlarm).
 */
internal class SibionicsWatchdog(private val context: Context, private val onTick: () -> Unit) {

    private val action = "${context.packageName}.sibionics.WATCHDOG"
    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
    private val alarm: PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(action).setPackage(context.packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    @Volatile
    private var running = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!running) return
            onTick()
            schedule()
        }
    }

    @Synchronized
    fun start() {
        if (running) return
        running = true
        val filter = IntentFilter(action)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        schedule()
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        alarmManager?.cancel(alarm)
        runCatching { context.unregisterReceiver(receiver) }
    }

    /** A live commit has just proved the link. Let that event move the same alarm to the
     * silence deadline instead of waking a sleeping phone throughout a healthy session. */
    fun onLiveReading(ageMs: Long) {
        if (ageMs in 0L..SibionicsBleManager.STREAMING_TIMEOUT_MS)
            schedule(SibionicsBleManager.WATCHDOG_SILENCE_MS - ageMs)
    }

    @Synchronized
    private fun schedule(delayMs: Long = INTERVAL_MS) {
        if (!running) return
        alarmManager?.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(INTERVAL_MS),
            alarm,
        )
    }

    private companion object {

        const val INTERVAL_MS = 2L * 60L * 1000L
    }
}
