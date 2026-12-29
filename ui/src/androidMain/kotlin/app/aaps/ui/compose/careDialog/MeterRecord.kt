package app.aaps.ui.compose.careDialog

import java.math.BigDecimal
import java.time.DateTimeException
import java.time.LocalDateTime

/** Bluetooth SIG GLS 1.0.1 §§3.1, 3.4.3.4. Meter-local clock and original display units only. */
internal data class MeterRecord(
    val sequence: Int, val local: LocalDateTime, val offsetMinutes: Int, val value: BigDecimal,
    val mmol: Boolean, val contextFollows: Boolean
)

private fun ByteArray.u8(at: Int) = this[at].toInt() and 255
private fun ByteArray.u16(at: Int) = u8(at) or (u8(at + 1) shl 8)

internal fun parseMeasurement(packet: ByteArray, previousOffset: Int? = null): MeterRecord? {
    if (packet.size !in 13..17) return null
    val flags = packet.u8(0)
    if (flags and 0xe0 != 0 || flags and 2 == 0) return null
    val hasOffset = flags and 1 != 0
    val hasStatus = flags and 8 != 0
    val start = if (hasOffset) 12 else 10
    if (packet.size != start + 3 + (if (hasStatus) 2 else 0)) return null
    val offset = if (hasOffset) packet.u16(10).toShort().toInt() else previousOffset ?: return null
    if (offset !in -1440..1440 || packet.u16(3) !in 1582..9999) return null
    val local = try {
        LocalDateTime.of(packet.u16(3), packet.u8(5), packet.u8(6), packet.u8(7),
            packet.u8(8), packet.u8(9)).plusMinutes(offset.toLong())
    } catch (_: DateTimeException) { return null }
    // Only capillary blood or plasma sampled at a finger. Reject control solution and any status alarm.
    if (packet.u8(start + 2) !in listOf(0x11, 0x12) || hasStatus && packet.u16(start + 3) != 0) return null
    val raw = packet.u16(start)
    val mantissa = raw and 0xfff
    if (mantissa !in 1..2045) return null // zero, negatives and all reserved SFLOAT mantissas
    val exponent = raw.toShort().toInt() shr 12
    val mmol = flags and 4 != 0
    val value = BigDecimal.valueOf(mantissa.toLong()).scaleByPowerOfTen(exponent + if (mmol) 3 else 5).stripTrailingZeros()
    if (value.scale() > 3 || value > BigDecimal(if (mmol) 100 else 1800)) return null
    return MeterRecord(packet.u16(1), local, offset, value, mmol, flags and 16 != 0)
}

internal sealed interface MeterResult {
    data class Read(val record: MeterRecord) : MeterResult
    data object NoRecords : MeterResult
    data object Unsupported : MeterResult
    data object Failed : MeterResult
    data object Ambiguous : MeterResult
    data object Timeout : MeterResult
}

/** One report, never a streaming BG source. The success indication must close the same procedure. */
internal class MeterReport {
    private var latest: MeterRecord? = null
    private var needContext = false
    private var count = 0
    private var rejected = false

    fun sample(bytes: ByteArray) {
        val old = latest
        val next = parseMeasurement(bytes, old?.offsetMinutes)
        if (next == null || needContext) { rejected = true; return }
        if (old == next) return
        // GLS allows an additional reading taken during the request. Otherwise refuse conflicting history.
        if (++count > 2 || old != null && (next.sequence != ((old.sequence + 1) and 65535) ||
                next.local <= old.local)) { rejected = true; return }
        latest = next
        needContext = next.contextFollows
    }

    fun context(bytes: ByteArray) {
        if (!needContext || bytes.size < 3 || bytes.u16(1) != latest?.sequence) rejected = true
        needContext = false
    }

    fun finish(indication: ByteArray): MeterResult {
        if (indication.size != 4 || indication.u8(0) != 6 || indication.u8(1) != 0 || indication.u8(2) != 1)
            return MeterResult.Failed
        if (rejected || needContext) return MeterResult.Ambiguous
        val record = latest
        return when (indication.u8(3)) {
            1 -> if (record != null) MeterResult.Read(record) else MeterResult.Ambiguous
            6 -> if (record == null) MeterResult.NoRecords else MeterResult.Ambiguous
            2, 4, 9 -> MeterResult.Unsupported
            else -> MeterResult.Failed
        }
    }
}
