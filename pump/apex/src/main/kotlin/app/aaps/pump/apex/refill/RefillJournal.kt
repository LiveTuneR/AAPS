package app.aaps.pump.apex.refill

import app.aaps.core.data.model.TE
import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import app.aaps.pump.apex.connectivity.commands.pump.PumpObject
import app.aaps.pump.apex.connectivity.commands.pump.PumpObjectModel
import app.aaps.pump.apex.utils.getUnsignedShort
import org.joda.time.DateTimeZone
import org.joda.time.LocalDateTime

// Wire format and polling policy adapted from the AGPL-3.0 Apex driver v4 2026.12.25.1,
// russoturisto2026-create/aaps-apex-driver, protocol/ApexRefillRecord.kt and refill/RefillJournal.kt.
// The existing transport verifies the frame checksum before dispatch.
internal class RefillFrame(command: PumpCommand) : PumpObjectModel(PumpObject.RefillEntry) {
    val count = command.recordCount
    val bytes = command.objectData
    val index = bytes.getOrNull(1)?.toInt()?.and(255) ?: -1

    override fun validate(): String? = when {
        bytes.firstOrNull()?.toInt() != 4 -> "Unexpected refill object"
        count == 0 && bytes.size !in 1..2 -> "Invalid empty refill"
        count != 0 && (bytes.size != 12 || index !in 0 until count) -> "Invalid refill slot"
        else -> null
    }

    fun read(protocolMinor: Int, zone: DateTimeZone): RefillRecord? {
        if (count == 0 || validate() != null || protocolMinor !in 10..12) return null
        val parts = IntArray(6) { i ->
            val byte = bytes[i + 2].toInt() and 255
            if (protocolMinor == 10) {
                val hi = byte shr 4
                val lo = byte and 15
                if (hi > 9 || lo > 9) return null
                10 * hi + lo
            } else byte
        }
        if (parts[0] !in 1..99) return null
        val time = try {
            val wall = LocalDateTime(2000 + parts[0], parts[1], parts[2], parts[3], parts[4], parts[5])
            val converted = wall.toDateTime(zone)
            if (converted.withEarlierOffsetAtOverlap() != converted.withLaterOffsetAtOverlap()) return null
            converted.millis
        } catch (_: IllegalArgumentException) {
            return null
        }
        val type = when (getUnsignedShort(bytes, 10)) {
            0 -> TE.Type.CANNULA_CHANGE
            1 -> TE.Type.INSULIN_CHANGE
            else -> return null
        }
        return RefillRecord(type, time, getUnsignedShort(bytes, 8))
    }
}

internal data class RefillRecord(val type: TE.Type, val time: Long, val steps: Int)
internal data class RefillStatus(
    val checkedAt: Long = 0L,
    val reservoir: Long? = null,
    val cannula: Long? = null,
    val retry: Boolean = false,
    val skipped: Boolean = false
)

/** A complete negative response is different from silence. No partial set may advance a refill time. */
internal fun readRefillJournal(
    frames: List<RefillFrame>, protocolMinor: Int, now: Long, zone: DateTimeZone
): List<RefillRecord>? {
    if (frames.isEmpty() || protocolMinor !in 10..12 || frames.any { it.validate() != null }) return null
    val count = frames.first().count
    if (count == 0) return if (frames.size == 1) emptyList() else null
    if (frames.size != count || frames.any { it.count != count } || frames.distinctBy { it.index }.size != count) return null
    val latest = linkedMapOf<TE.Type, RefillRecord>()
    var previous = now
    for (frame in frames.sortedBy { it.index }) {
        val record = frame.read(protocolMinor, zone) ?: return null
        if (record.time > previous) return null // future or ambiguous across a clock rollback
        previous = record.time
        latest.putIfAbsent(record.type, record)
        if (latest.size == 2) break
    }
    return latest.values.toList()
}

/** Writes only care events using PumpSync. The amount primed is descriptive, never a delivered dose. */
internal suspend fun importRefills(
    records: List<RefillRecord>,
    current: () -> Boolean,
    last: suspend (TE.Type) -> Long?,
    insert: suspend (RefillRecord) -> Boolean
): Boolean {
    for (row in records) {
        if (!current()) return false
        if ((last(row.type) ?: 0L) >= row.time) continue
        if (!current()) return false
        if (!insert(row) && (last(row.type) ?: 0L) < row.time) return false
    }
    return current()
}

/** Uses only existing status/heartbeat events. No alarm, timer or immediate retry on failure. */
internal class RefillSchedule {
    private var pump = ""
    private var lastLevel: Double? = null
    private var readSlot: Long? = null
    private var growthAt: Long? = null
    private var priorSample: Long? = null
    private var growthSince: Long? = null
    private var triedAt: Long? = null
    private var retry = false

    @Synchronized fun reset() {
        pump = ""
        lastLevel = null
        readSlot = null
        growthAt = null
        priorSample = null
        growthSince = null
        triedAt = null
        retry = false
    }

    @Synchronized fun observe(serial: String, level: Double, elapsed: Long, at: Long = System.currentTimeMillis()) {
        if (serial != pump) {
            reset()
            pump = serial
        }
        val prior = lastLevel
        if (prior != null && level - prior >= 5.0 && growthAt == null) {
            growthAt = elapsed
            growthSince = priorSample
        }
        lastLevel = level
        priorSample = at
    }

    @Synchronized fun begin(serial: String, elapsed: Long, at: Long): Boolean {
        if (serial.isBlank() || serial != pump) return false
        if (triedAt?.let { elapsed - it in 0L until 60_000L } == true) return false
        if (growthAt?.let { elapsed - it !in 0L..HALF_HOUR } == true) {
            growthAt = null
            growthSince = null
        }
        if (!retry && growthAt == null && readSlot == at / HALF_HOUR) return false
        triedAt = elapsed
        retry = true
        return true
    }

    @Synchronized fun complete(serial: String, at: Long, tubing: Long?) {
        if (serial != pump) return
        retry = false
        readSlot = at / HALF_HOUR
        if (tubing != null && growthSince?.let { tubing > it } == true) {
            growthAt = null
            growthSince = null
        }
    }

    private companion object { const val HALF_HOUR = 1_800_000L }
}
