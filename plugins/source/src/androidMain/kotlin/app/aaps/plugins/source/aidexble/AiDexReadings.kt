package app.aaps.plugins.source.aidexble

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import tk.glucodata.drivers.aidex.native.crypto.Crc16CcittFalse
import tk.glucodata.drivers.aidex.native.protocol.AiDexOpcodes
import tk.glucodata.drivers.aidex.native.protocol.AiDexParser
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneOffset

internal const val MINUTE_MS = 60_000L
internal const val MAX_AGE_MS = 3 * MINUTE_MS
internal const val MAX_HISTORY = 24 * 60

/** A sensor-provided clock is required. Neither the connection time nor "now" is a session start. */
internal fun sessionStart(bytes: ByteArray, now: Long): Long? {
    if (bytes.size != 9) return null
    val p = AiDexParser.parseLocalStartTimePayload(bytes) ?: return null
    if (p.isAllZeros || p.year !in 2000..2099 || p.tzQuarters !in -48..56 || p.dstQuarters !in listOf(0, 2, 4, 8)) return null
    return try {
        val offset = ZoneOffset.ofTotalSeconds((p.tzQuarters + p.dstQuarters) * 900)
        LocalDateTime.of(p.year, p.month, p.day, p.hour, p.minute, p.second)
            .toInstant(offset).toEpochMilli().takeIf { it <= now }
    } catch (_: DateTimeException) {
        null
    }
}

internal data class SensorMinute(val minute: Int, val mgdl: Double) {
    fun value(start: Long) = GV(timestamp = start + minute * MINUTE_MS, value = mgdl, raw = null,
        noise = null, trendArrow = TrendArrow.NONE, sourceSensor = SourceSensor.AIDEX_X)
}

internal fun livePoint(bytes: ByteArray): SensorMinute? {
    if (bytes.size != AiDexOpcodes.DATA_FRAME_LENGTH) return null
    val frame = AiDexParser.parseDataFrame(bytes) ?: return null
    if (Crc16CcittFalse.checksum(bytes.copyOfRange(0, bytes.size - 2)) != frame.crc16 ||
        !frame.isValid || AiDexOpcodes.scalingFactor(frame.opcode) == null) return null
    return SensorMinute(frame.timeOffsetMinutes, frame.glucoseMgDl.toDouble())
}

private fun u16(bytes: ByteArray, index: Int) =
    (bytes[index].toInt() and 255) or ((bytes[index + 1].toInt() and 255) shl 8)

internal fun historyBounds(bytes: ByteArray, newestLive: Int, fromMinute: Int): IntRange? {
    if (bytes.size != 10 || bytes[0].toInt() != AiDexOpcodes.GET_HISTORY_RANGE ||
        bytes[1].toInt() != 0 || !Crc16CcittFalse.validateResponse(bytes)) return null
    val newest = minOf(u16(bytes, 6), newestLive - 1)
    val oldest = maxOf(u16(bytes, 4), newestLive - MAX_HISTORY, fromMinute)
    return oldest..newest
}

internal data class HistoryPage(val points: List<SensorMinute>, val next: Int)

internal fun historyPage(bytes: ByteArray, expectedMinute: Int, end: Int): HistoryPage? {
    if (bytes.size < 8 || bytes.size % 2 != 0 || bytes[0].toInt() != AiDexOpcodes.GET_HISTORIES_RAW ||
        bytes[1].toInt() != 0 || !Crc16CcittFalse.validateResponse(bytes)) return null
    val values = AiDexParser.parseHistoryResponse(bytes.copyOfRange(2, bytes.size - 2))
    if (values.firstOrNull()?.timeOffsetMinutes != expectedMinute || expectedMinute !in 0..end) return null
    val points = values.filter {
        it.timeOffsetMinutes <= end && !it.isSentinel && !it.statusBit &&
            it.glucoseMgDl in AiDexOpcodes.MIN_VALID_GLUCOSE..AiDexOpcodes.MAX_VALID_GLUCOSE
    }.map { SensorMinute(it.timeOffsetMinutes, it.glucoseMgDl.toDouble()) }
    return HistoryPage(points, values.last().timeOffsetMinutes + 1)
}

/** A single connection owns this timeline. The callback completes only after durable insertion. */
internal class AiDexTimeline(
    val startMs: Long,
    private val now: () -> Long,
    private val write: suspend (List<GV>, Boolean) -> Unit
) {
    var lastLive: SensorMinute? = null
        private set
    var through: Int = -1
        private set
    var recovered = 0
        private set

    suspend fun live(point: SensorMinute): Boolean {
        if (point.minute !in 0..65534 || point.mgdl !in 20.0..500.0) return false
        val gv = point.value(startMs)
        if (now() - gv.timestamp !in 0..MAX_AGE_MS) return false
        val previous = lastLive
        if (previous != null && point.minute <= previous.minute) return false
        write(listOf(gv), false)
        if (now() - gv.timestamp !in 0..MAX_AGE_MS) return false
        lastLive = point
        return true
    }

    suspend fun page(page: HistoryPage, expected: Int, end: Int): Boolean {
        val live = lastLive ?: return false
        if (expected !in 0..end || end >= live.minute || page.next <= expected ||
            (through >= 0 && expected != through + 1) || page.points.any {
                it.minute !in expected..end || it.minute >= page.next || it.mgdl !in 20.0..500.0
            }) return false
        val rows = page.points.map { it.value(startMs) }
        if (rows.any { it.timestamp > now() } || rows.zipWithNext().any { (x,y) -> x.timestamp >= y.timestamp }) return false
        if (rows.isNotEmpty()) write(rows, true)
        through = minOf(page.next - 1, end)
        recovered += rows.size
        return true
    }
}
