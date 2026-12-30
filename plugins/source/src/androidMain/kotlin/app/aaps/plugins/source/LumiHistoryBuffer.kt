package app.aaps.plugins.source

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * LumiFlex sends the live head and its repairs as separate broadcasts. The queue is shared by
 * serialized AiDEX workers. A repair can be drained only by a later live observation, never by
 * another repair, startup, a timer, or a duplicate WorkManager delivery.
 */
internal class LumiHistoryBuffer(private val root: File) {
    internal data class Row(val time: Long, val value: Double, val head: Long, val conflict: Boolean = false) {
        fun gv() = GV(timestamp = time, value = value, raw = null, noise = null, trendArrow = TrendArrow.NONE,
            sourceSensor = SourceSensor.AIDEX)
    }

    private val file = File(root, "lumiflex-pending-v1.bin")

    private fun read(): List<Row> = try {
        decode()
    } catch (e: Exception) {
        if (e !is java.io.EOFException && e !is IllegalArgumentException) throw e
        Files.move(file.toPath(), File(root, file.name + ".invalid").toPath(), StandardCopyOption.REPLACE_EXISTING)
        app.aaps.core.data.diagnostics.EnergyRuntimeCounters.add("lumi.historyCorrupt")
        emptyList()
    }

    private fun decode(): List<Row> {
        if (!file.exists()) return emptyList()
        return DataInputStream(file.inputStream().buffered()).use { input ->
            require(input.readInt() == MAGIC)
            val n = input.readInt()
            require(n in 0..LIMIT)
            List(n) {
                Row(input.readLong(), input.readDouble(), input.readLong(), input.readBoolean()).also { r ->
                    require(valid(r.time, r.value, r.head))
                }
            }.also { require(input.read() == -1) }
        }
    }

    private fun commit(rows: Collection<Row>) {
        if (rows.isEmpty()) {
            Files.deleteIfExists(file.toPath())
            return
        }
        val tmp = File(root, file.name + ".new")
        tmp.outputStream().use { stream ->
            val output = DataOutputStream(stream.buffered())
            output.writeInt(MAGIC)
            output.writeInt(rows.size)
            for (p in rows) {
                output.writeLong(p.time)
                output.writeDouble(p.value)
                output.writeLong(p.head)
                output.writeBoolean(p.conflict)
            }
            output.flush()
            stream.fd.sync()
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun offer(time: Long, value: Double, head: Long, now: Long): Boolean = synchronized(lock) {
        if (!valid(time, value, head) || time !in (now - RETAIN)..now || head > now) return false
        val rows = read().filter { it.time >= now - RETAIN }.associateBy { it.time }.toSortedMap()
        val previous = rows[time]
        val entry = Row(time, value, maxOf(previous?.head ?: 0L, head),
            previous != null && (previous.conflict || previous.value != value))
        if (entry == previous) return !entry.conflict
        rows[time] = entry
        if (rows.size > LIMIT) rows.remove(rows.firstKey())
        commit(rows.values)
        !entry.conflict && rows.containsKey(time)
    }

    fun before(liveTime: Long, now: Long): List<Row> = synchronized(lock) {
        if (liveTime !in (now - MINUTE)..now) return emptyList()
        read().filter { !it.conflict && it.time >= now - RETAIN && it.time < liveTime && it.head <= liveTime &&
            (liveTime - it.time) % MINUTE == 0L }
    }

    fun acknowledge(rows: List<Row>, now: Long): Unit = synchronized(lock) {
        if (rows.isEmpty()) return
        val committed = rows.toSet()
        commit(read().filter { it.time >= now - RETAIN && it !in committed })
    }

    companion object {
        private const val MAGIC = 0x4c554d31
        private const val MINUTE = 60_000L
        private const val RETAIN = 24 * 60 * MINUTE
        private const val LIMIT = 240 // four full 60-point bridge windows
        private val lock = Any()

        private fun valid(time: Long, value: Double, head: Long) =
            time >= 946_684_800_000L && value.isFinite() && value in 1.0..1800.0 &&
            // A 60-point gap can be delivered over several later heads during RC5's one hour retention.
            (head == 0L || (head - time in MINUTE..120 * MINUTE && (head - time) % MINUTE == 0L))
    }
}
