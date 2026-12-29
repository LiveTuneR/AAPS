package app.aaps.pump.apex.shadow

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.IDs
import app.aaps.core.data.model.TB
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.objects.extensions.convertedToAbsolute

internal const val MINUTE_MS = 60_000L
internal const val MAX_SPAN_MS = 20 * MINUTE_MS

internal sealed interface LocalReading {
    data class Units(val scheduled: Double, val temporary: Double, val bolus: Double, val concentration: Double) : LocalReading {
        val basal get() = scheduled + temporary
    }
    enum class Missing : LocalReading { PROFILE, CONCENTRATION, HISTORY, OVERLAP, UNCONFIRMED, FOREIGN }
}

/**
 * Read the actual Apex9 rows, not a reconstruction from the current status or reservoir.
 * Like V4 aaps/AapsToday, use [from, until), including the TBR already active at from.
 * Split at minute boundaries and at the exact start/end of each temporary basal.
 */
internal class ShadowHistory(private val db: PersistenceLayer, private val profiles: ProfileFunction) {
    suspend fun read(serial: String, from: Long, until: Long): LocalReading {
        if (serial.isBlank() || until - from !in 1..MAX_SPAN_MS) return LocalReading.Missing.HISTORY
        fun owned(ids: IDs) = ids.pumpSerial == serial && ids.pumpType == PumpType.APEX_TRUCARE_III
        val rows = (db.getTemporaryBasalsActiveAt(from) + db.getTemporaryBasalsStartingFromTimeToTime(from, until - 1, true))
            .filter { it.isValid && it.referenceId == null && it.end > from && it.timestamp < until }
            .distinct().sortedBy { it.timestamp }
        if (rows.any { !owned(it.ids) }) return LocalReading.Missing.FOREIGN
        if (rows.any { it.ids.pumpId == null || !it.rate.isFinite() || it.rate < 0 }) return LocalReading.Missing.UNCONFIRMED
        if (rows.zipWithNext().any { (a, b) -> a.end > b.timestamp }) return LocalReading.Missing.OVERLAP

        val boluses = db.getBolusesFromTimeToTime(from, until - 1, true)
            .filter { it.isValid && it.referenceId == null && it.timestamp >= from && it.timestamp < until && it.type != BS.Type.PRIMING }
        if (boluses.any { !owned(it.ids) || it.isBasalInsulin }) return LocalReading.Missing.FOREIGN
        if (boluses.any { it.ids.pumpId == null || !it.amount.isFinite() || it.amount < 0 } ||
            boluses.distinctBy { it.ids.pumpId }.size != boluses.size) return LocalReading.Missing.UNCONFIRMED

        var concentration: Double? = null
        var scheduled = 0.0
        var temp = 0.0
        var t = from
        var i = 0
        while (t < until) {
            val profile = profiles.getProfile(t) ?: return LocalReading.Missing.PROFILE
            val c = profile.insulinConcentration()
            if (!c.isFinite() || c <= 0 || (concentration != null && concentration != c)) return LocalReading.Missing.CONCENTRATION
            concentration = c
            val row: TB? = rows.getOrNull(i)
            val active = row?.takeIf { it.timestamp <= t }
            val end = minOf(until, t - t % MINUTE_MS + MINUTE_MS, active?.end ?: row?.timestamp ?: until)
            val rate = active?.convertedToAbsolute(t, profile) ?: profile.getBasal(t)
            if (!rate.isFinite() || rate < 0 || end <= t) return LocalReading.Missing.HISTORY
            val units = rate * (end - t) / 3_600_000.0
            if (active == null) scheduled += units else temp += units
            if (end == active?.end) i++
            t = end
        }
        val factor = concentration ?: return LocalReading.Missing.PROFILE
        if (boluses.any { it.iCfg.concentration != factor }) return LocalReading.Missing.CONCENTRATION
        return LocalReading.Units(scheduled, temp, boluses.sumOf { it.amount }, factor)
    }
}
