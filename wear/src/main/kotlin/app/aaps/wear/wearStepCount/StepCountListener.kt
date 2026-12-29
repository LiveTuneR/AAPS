package app.aaps.wear.wearStepCount

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import app.aaps.wear.sensorWallTime
import android.os.Build
import android.util.Log
import androidx.annotation.VisibleForTesting
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.rx.weardata.StepWindows
import app.aaps.wear.comm.IntentWearToMobile
import io.reactivex.rxjava3.disposables.Disposable
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

class StepCountListener(
    private val ctx: Context,
    private val aapsLogger: AAPSLogger,
    aapsSchedulers: AapsSchedulers
) : SensorEventListener, Disposable {

    private val samplingIntervalMillis = 40_000L

    // A single short critical section for the counters and their measurement time.
    private val stepsMap = mutableMapOf<Long, Int>()
    private val device = (Build.MANUFACTURER ?: "unknown") + " " + (Build.MODEL ?: "unknown")
    private val fiveMinutesInMs = 300000
    private val numOf5MinBlocksToKeep = 40
    private var previousStepCount = -1
    private var lastStepAt = 0L
    @Volatile private var schedule: Disposable? = null
    private var movementDetected = false
    private val manager = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager?
    private var movementSensor: Sensor? = null

    init {
        aapsLogger.info(LTag.WEAR, "Create ${javaClass.simpleName}")
        val counter = register(Sensor.TYPE_STEP_COUNTER)
        if (counter == null) {
            aapsLogger.warn(LTag.WEAR, "No step counter registered")
        } else {
            // Only the first movement arms the counter. Avoid continuous accelerometer callbacks.
            movementSensor = register(Sensor.TYPE_STEP_DETECTOR) ?: register(Sensor.TYPE_ACCELEROMETER)
            if (movementSensor == null) movementDetected = true // counter-only watch: baseline first
            schedule = aapsSchedulers.io.schedulePeriodicallyDirect(
                ::send, samplingIntervalMillis, samplingIntervalMillis, TimeUnit.MILLISECONDS
            )
        }
    }

    private fun register(type: Int): Sensor? {
        val sensors = manager ?: return null
        return try {
            sensors.getDefaultSensor(type)?.takeIf {
                sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
        } catch (_: SecurityException) { null }
    }

    private fun armCounter() {
        if (movementDetected) return
        movementDetected = true
        movementSensor?.let { manager?.unregisterListener(this, it) }
        movementSensor = null
    }

    internal var onSample: (EventData.ActionStepsRate) -> Unit = { sample ->
        StepWindows.expand(sample).forEach { steps ->
            ctx.startForegroundService(IntentWearToMobile(ctx, steps))
        }
    }

    override fun isDisposed() = schedule == null

    @Synchronized override fun dispose() {
        val active = schedule ?: return
        schedule = null
        aapsLogger.info(LTag.WEAR, "Dispose ${javaClass.simpleName}")
        active.dispose()
        manager?.unregisterListener(this)
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
        Log.i(LTag.WEAR.name, "onAccuracyChanged: Sensor: $sensor; accuracy: $accuracy")
    }

    private fun currentTimeIn5Min(time: Long = System.currentTimeMillis()): Long {
        return (time / fiveMinutesInMs.toDouble()).roundToLong()
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor?.type) {
            Sensor.TYPE_STEP_DETECTOR -> {
                if (event.values.firstOrNull()?.let { it > 0 } == true) armCounter()
            }

            Sensor.TYPE_ACCELEROMETER -> {
                val limit = 1.0f
                if (event.values.any { kotlin.math.abs(it) > limit }) {
                    armCounter()
                }
            }

            Sensor.TYPE_STEP_COUNTER  -> synchronized(stepsMap) {
                if (movementDetected && event.values.isNotEmpty() && event.values[0].isFinite() && event.values[0] >= 0) {
                    val now = currentTimeIn5Min()
                    val stepCount = event.values[0].toInt()
                    if (previousStepCount >= 0) {
                        var recentStepCount = stepCount - previousStepCount
                        if (recentStepCount > 0) {
                            lastStepAt = sensorWallTime(event.timestamp, SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis())
                        } else if (recentStepCount < 0) {
                            // Counter reset: establish a new baseline, never subtract already counted steps.
                            previousStepCount = stepCount
                            lastStepAt = 0L
                            return
                        }
                        recentStepCount += stepsMap[now] ?: 0
                        stepsMap[now] = recentStepCount
                    }
                    previousStepCount = stepCount

                    if (stepsMap.size > numOf5MinBlocksToKeep) {
                        val removeBefore = now - numOf5MinBlocksToKeep
                        stepsMap.entries.removeIf { it.key < removeBefore }
                    }
                }
            }
        }
    }

    private fun send() {
        if (isDisposed) return
        val now = System.currentTimeMillis()
        send(now, currentTimeIn5Min(now))
    }

    @VisibleForTesting
    fun send(timestampMillis: Long, bucket: Long = currentTimeIn5Min()) {
        val sample = synchronized(stepsMap) {
            var five = 0
            var ten = 0
            var fifteen = 0
            var thirty = 0
            var hour = 0
            var threeHours = 0
            for ((time, count) in stepsMap) {
                val age = bucket - time
                // Short windows end at the last completed block. Longer windows include this block.
                if (age !in 0L..35L) continue
                if (age == 1L) five += count
                if (age in 1L..2L) ten += count
                if (age in 1L..3L) fifteen += count
                if (age < 6L) thirty += count
                if (age < 12L) hour += count
                threeHours += count
            }
            EventData.ActionStepsRate(
                duration = 300_000L, timestamp = timestampMillis, device = device,
                steps5min = five, steps10min = ten, steps15min = fifteen,
                steps30min = thirty, steps60min = hour, steps180min = threeHours,
                lastStepAt = lastStepAt, allStepWindows = true
            )
        }
        // Never hold the sensor lock during serialization or transport.
        onSample(sample)
    }
}
