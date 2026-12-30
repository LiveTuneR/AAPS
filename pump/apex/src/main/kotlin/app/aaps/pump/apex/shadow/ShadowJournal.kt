package app.aaps.pump.apex.shadow

import app.aaps.pump.apex.diagnostics.ApexTraceSanitizer
import java.io.File
import java.io.OutputStream
import java.util.Locale
import kotlin.math.abs

/** Session totals are only for disjoint closed intervals. A deferred attempt can be recovered later. */
internal data class ShadowStatus(
    val last: Observation? = null,
    val intervals: Int = 0,
    val minutes: Long = 0,
    val deferred: Int = 0,
    val v4: Double = 0.0,
    val aaps: Double = 0.0,
    val bolus: Double = 0.0,
    val pendingAttempts: Int = 0,
    val maxAbs: Double = 0.0,
    val storageError: Boolean = false
) {
    fun plus(row: Observation): ShadowStatus {
        if (row.verdict != Verdict.COMPARABLE)
            return copy(
                last = row,
                deferred = deferred + if (row.verdict == Verdict.BASELINE) 0 else 1,
                pendingAttempts = pendingAttempts + if (row.verdict == Verdict.BOLUS_PENDING) 1 else 0
            )
        return copy(
            last = row,
            intervals = intervals + 1,
            minutes = minutes + (row.pulse.minute - row.from!!) / MINUTE_MS,
            v4 = v4 + row.basal!!,
            aaps = aaps + row.units!!.basal,
            bolus = bolus + row.bolus!!,
            maxAbs = maxOf(maxAbs, abs(row.basalDelta!!))
        )
    }
}

/** App-private, per pump. No serial, therapy IDs, free text or BLE payloads in the user-selected CSV. */
internal class ShadowJournal(root: File, serial: String) {
    private val dir = File(root, "apex-shadow-v1")
    private val key = ApexTraceSanitizer.anonymize(serial.also { require(it.isNotBlank()) })
    private var lastPrune: Long? = null

    fun append(row: Observation) = synchronized(lock) {
        val today = row.pulse.wall / DAY
        if (lastPrune != today) {
            dir.mkdirs()
            dir.listFiles()?.forEach { file ->
                if (file.extension == "csv" && file.nameWithoutExtension.substringBefore('-').toLongOrNull()?.let { it < today - 6 } == true)
                    file.delete()
            }
            lastPrune = today
        }
        val file = file(today)
        check(file.length() < 1_048_576)
        file.appendText(row.csv() + "\n")
    }

    /** Snapshot under lock, outside the possibly slow document provider. */
    fun export(now: Long, output: OutputStream) {
        val today = now / DAY
        val files = synchronized(lock) {
            (today - 6..today).mapNotNull { day -> file(day).takeIf { it.isFile }?.readBytes() }
        }
        output.write((HEADER + "\n").toByteArray())
        for (contents in files) output.write(contents)
    }

    private fun file(day: Long) = File(dir, "${day}-${key}.csv")

    /** Historical view for the combined archive. Copy only this pump's files, never a serial or a path. */
    fun snapshot(fromUtc: Long, toUtc: Long): String? {
        require(fromUtc <= toUtc)
        val days = (maxOf(fromUtc / DAY, toUtc / DAY - 6)..toUtc / DAY)
        val blocks = synchronized(lock) {
            days.mapNotNull { day -> file(day).takeIf { it.isFile }?.readText() }
        }
        if (blocks.isEmpty()) return null
        val result = StringBuilder(HEADER).append('\n')
        for (block in blocks) for (line in block.lineSequence()) {
            if (line.isBlank()) continue
            val at = line.substringBefore(',').toLongOrNull() ?: error("Invalid comparison timestamp")
            if (at !in fromUtc..toUtc) continue
            val fields = line.split(',')
            require(fields.size == HEADER.count { it == ',' } + 1 && fields.all { field ->
                field.isEmpty() || field == "true" || field == "false" ||
                    field.all { it in 'A'..'Z' || it == '_' } || field.toDoubleOrNull()?.isFinite() == true ||
                    DAY_LABEL.matches(field)
            })
            result.append(line).append('\n')
        }
        return result.toString().takeIf { result.length > HEADER.length + 1 }
    }

    private fun Observation.csv(): String {
        fun Double?.field() = this?.let { String.format(Locale.ROOT, "%.9f", it) }
        return listOf(
            pulse.wall, pulse.pumpTime, pulse.zone.getOffset(pulse.wall), pulse.protocol, verdict.name,
            (local as? LocalReading.Missing)?.name, pulse.statusSteps, top?.date, top?.steps?.scheduled, top?.steps?.temporary,
            top?.steps?.bolus, pulse.suspended, from, pulse.minute, midnight, movement?.scheduled, movement?.temporary,
            movement?.bolus, units?.concentration.field(), basal.field(), units?.scheduled.field(), units?.temporary.field(),
            units?.basal.field(), basalDelta.field(), bolus.field(), units?.bolus.field(), bolusDelta.field()
        ).joinToString(",") { it?.toString().orEmpty() }
    }

    companion object {
        private val lock = Any()
        private val DAY_LABEL = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
        private const val DAY = 86_400_000L
        const val HEADER = "heartbeat_ms,pump_ms,utc_offset_ms,protocol_minor,result,missing,status_steps,pump_day," +
            "day_scheduled_steps,day_temp_steps,day_bolus_steps,suspended,from_ms,to_ms,midnight,scheduled_steps,temp_steps," +
            "bolus_steps,concentration,v4_basal_u,aaps_scheduled_u,aaps_temp_u,aaps_basal_u,basal_delta_u,v4_bolus_u,aaps_bolus_u,bolus_delta_u"
    }
}
