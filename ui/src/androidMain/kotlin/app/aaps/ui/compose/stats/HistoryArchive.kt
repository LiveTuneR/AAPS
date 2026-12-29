package app.aaps.ui.compose.stats

import android.content.Context
import android.util.AtomicFile
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class LumiPoint(val time: Long, val value: Double)
internal data class LumiGap(val before: GV, val after: GV, val points: List<LumiPoint>) {
    val minutesMissing: Int get() = ((after.timestamp / 60_000L) - (before.timestamp / 60_000L) - 1).toInt()
}

internal data class LumiPlan(val gaps: List<LumiGap>, val matched: Int, val conflicts: Int, val received: Int) {
    val accepted get() = gaps.sumOf { it.points.size }
}

/**
 * A separate, non-therapeutic history. It is not a CGM source. Never insert into the treatments
 * database, send RxBus events, change sensor state or hand imported rows to a dosing calculation.
 * A local deletion or a different sensor is a barrier. A time match alone is insufficient.
 */
internal object HistoryArchive {
    const val WEEK = 7L * 24 * 60 * 60 * 1000
    const val LIMIT = 10081
    private const val MIN = 60_000L
    private const val DAY = 24 * 60 * MIN
    private const val MAGIC = 0x4c554d31
    private val serial = MutableStateFlow(0)
    val revision = serial.asStateFlow()

    fun validate(start: Long, end: Long, times: LongArray, mgdl: DoubleArray): List<LumiPoint> {
        require(start > 0 && end > start && end - start <= WEEK)
        require(times.size in 1..LIMIT && mgdl.size == times.size)
        return times.mapIndexed { i, t ->
            require(t in start until end && mgdl[i] in 1.0..1800.0)
            // One minute CGM. A duplicate can straddle two wall-clock minutes.
            require(i == 0 || (times[i - 1] / MIN < t / MIN && t - times[i - 1] >= MIN / 2))
            LumiPoint(t, mgdl[i])
        }
    }

    private fun anchor(local: GV, point: LumiPoint): Boolean =
        local.id > 0 && local.referenceId == null && local.isValid && local.sourceSensor == SourceSensor.AIDEX &&
            abs(local.timestamp - point.time) <= 1_000 && abs(local.value - point.value) < 0.51

    fun plan(native: List<GV>, received: List<LumiPoint>): LumiPlan {
        val byMinute = received.associateBy { it.time / MIN }
        val known = native.groupBy { it.timestamp / MIN }.toSortedMap()
        val gaps = mutableListOf<LumiGap>()
        var matched = 0
        var conflicts = 0
        var previous: GV? = null
        for ((minute, local) in known) {
            val point = byMinute[minute]
            val current = local.singleOrNull()?.takeIf { point != null && anchor(it, point) }
            if (point != null) {
                if (current != null) matched++ else conflicts++
            }
            val left = previous
            if (left != null && current != null && current.timestamp - left.timestamp in MIN + 1..DAY) {
                val inside = (left.timestamp / MIN + 1 until minute).mapNotNull { byMinute[it] }
                if (inside.isNotEmpty()) gaps.add(LumiGap(left, current, inside))
            }
            previous = current
        }
        return LumiPlan(gaps, matched, conflicts, received.size)
    }

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "lumi-review-v1.bin"))
    private data class Bound(val id: Long, val time: Long, val value: Double, val created: Long) {
        constructor(row: GV) : this(row.id, row.timestamp, row.value, row.dateCreated)
    }
    private data class Saved(val point: LumiPoint, val left: Bound, val right: Bound)

    private fun read(context: Context): MutableMap<Long, Saved> {
        val file = file(context)
        val rows = sortedMapOf<Long, Saved>()
        if (!file.baseFile.exists()) return rows
        DataInputStream(file.openRead().buffered()).use { input ->
            check(input.readInt() == MAGIC)
            fun bound() = Bound(input.readLong(), input.readLong(), input.readDouble(), input.readLong())
            val n = input.readInt()
            check(n in 0..525_600)
            repeat(n) {
                val sample = LumiPoint(input.readLong(), input.readDouble())
                val row = Saved(sample, bound(), bound())
                check(sample.value in 1.0..1800.0 && row.left.time < sample.time && sample.time < row.right.time)
                check(rows.put(sample.time / MIN, row) == null)
            }
            check(input.read() == -1)
        }
        return rows
    }

    @Synchronized
    fun save(context: Context, plan: LumiPlan): Int {
        val stored = read(context)
        val original = stored.size
        var changed = false
        for (gap in plan.gaps) {
            val left = Bound(gap.before)
            val right = Bound(gap.after)
            for (p in gap.points) {
                val candidate = Saved(p, left, right)
                val existing = stored[p.time / MIN]
                check(existing == null || existing.point == p)
                if (candidate != existing) {
                    stored[p.time / MIN] = candidate
                    changed = true
                }
            }
        }
        if (!changed) return 0
        check(stored.size <= 525_600)
        file(context).replaceReview { stream ->
            val data = DataOutputStream(stream.buffered())
            fun write(b: Bound) {
                data.writeLong(b.id)
                data.writeLong(b.time)
                data.writeDouble(b.value)
                data.writeLong(b.created)
            }
            data.writeInt(MAGIC)
            data.writeInt(stored.size)
            stored.values.forEach {
                data.writeLong(it.point.time)
                data.writeDouble(it.point.value)
                write(it.left)
                write(it.right)
            }
            data.flush()
        }
        check(read(context) == stored)
        serial.value++
        return stored.size - original
    }

    @Synchronized
    fun clear(context: Context) {
        file(context).clearPendingReview()
        file(context).delete()
        check(!file(context).baseFile.exists())
        serial.value++
    }

    fun isRecovered(row: GV) = row.id < 0

    @Synchronized
    fun forReview(context: Context, native: List<GV>, startMs: Long, endMs: Long): List<GV> {
        // An intervening reading, deletion or a duplicate at either endpoint invalidates
        // the old gap. Import again to verify any smaller gaps against the original source.
        val pairs = mutableMapOf<Bound, Bound>()
        var previous: Bound? = null
        for (minute in native.groupBy { it.timestamp / MIN }.toSortedMap().values) {
            val current = minute.singleOrNull()?.takeIf {
                it.id > 0 && it.isValid && it.referenceId == null && it.sourceSensor == SourceSensor.AIDEX
            }?.let { Bound(it) }
            val left = previous
            if (left != null && current != null && current.time - left.time in MIN + 1..DAY) pairs[left] = current
            previous = current
        }
        val rows = native.filterTo(mutableListOf()) {
            it.isValid && it.referenceId == null && it.timestamp in startMs..endMs && it.value >= 39 && it.value.isFinite()
        }
        for ((minute, saved) in read(context)) {
            val point = saved.point
            if (point.time !in startMs..endMs || pairs[saved.left] != saved.right ||
                minute <= saved.left.time / MIN || minute >= saved.right.time / MIN) continue
            rows += GV(id = -point.time, timestamp = point.time, value = point.value, raw = null,
                trendArrow = TrendArrow.NONE, noise = null, sourceSensor = SourceSensor.AIDEX)
        }
        return rows.sortedBy { it.timestamp }
    }
}
