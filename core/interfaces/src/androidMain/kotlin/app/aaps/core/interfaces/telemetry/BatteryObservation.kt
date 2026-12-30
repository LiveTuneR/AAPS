package app.aaps.core.interfaces.telemetry

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONObject
import java.nio.ByteBuffer

/** Triggered by an existing tick or incoming watch message. Never installs a timer or retains a receiver. */
class BatteryObservation {
    private var last: Long? = null

    @Synchronized fun due(elapsed: Long): Boolean {
        if (last?.let { elapsed - it in 0 until 900_000L } == true) return false
        last = elapsed
        return true
    }

    data class Level(val percent: Int, val plugged: Boolean, val charging: Boolean) {
        fun json(source: String, time: Long): JSONObject = JSONObject()
            .put("source", source).put("measuredAt", time).put("percent", percent)
            .put("plugged", plugged).put("charging", charging)
    }

    companion object {
        const val PATH_SUFFIX = "/observation/battery-v1"
        private const val SIZE = 13

        fun level(context: Context): Level? {
            val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
            val level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val plug = status.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
            val state = status.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            if (scale <= 0 || level !in 0..scale || plug < 0 || state < 0) return null
            return Level((100L * level / scale).toInt(), plug != 0,
                state == BatteryManager.BATTERY_STATUS_CHARGING || state == BatteryManager.BATTERY_STATUS_FULL)
        }

        /** Fixed-width diagnostics only. A different path from all Wear command traffic. */
        fun packet(level: Level, time: Long, pulse: Boolean, steps: Boolean): ByteArray =
            ByteBuffer.allocate(SIZE).putLong(time).put(level.percent.toByte())
                .put(if (level.plugged) 1 else 0).put(if (level.charging) 1 else 0)
                .put(if (pulse) 1 else 0).put(if (steps) 1 else 0).array()

        fun watch(data: ByteArray, now: Long): JSONObject? {
            if (data.size != SIZE || data[8].toInt() !in 0..100 || (9..12).any { data[it].toInt() !in 0..1 }) return null
            val time = ByteBuffer.wrap(data).long
            if (time <= 0L || time > now + 60_000L || now - time > 900_000L) return null
            return Level(data[8].toInt(), data[9].toInt() == 1, data[10].toInt() == 1).json("WEAR", time)
                .put("pulseEnabled", data[11].toInt() == 1).put("stepsEnabled", data[12].toInt() == 1)
        }
    }
}
