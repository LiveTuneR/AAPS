package app.aaps.core.interfaces.profile

import app.aaps.core.data.configuration.Constants
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.UnitDoublePreferenceKey
import kotlin.math.roundToInt

/** Display marks only. The current store uses mg/dL. Earlier versions may contain mmol/L. */
object OverviewMarks {
    private val low = UnitDoubleKey.OverviewLowMark
    private val high = UnitDoubleKey.OverviewHighMark

    fun contains(key: UnitDoublePreferenceKey) = key == low || key == high

    fun display(key: UnitDoublePreferenceKey, raw: Double, profile: ProfileUtil): Double =
        // A valid 25..35 mg/dL lower mark must not go through the generic "<36 = mmol/L" detector.
        if (key == low && raw >= low.minMgdl) profile.fromMgdlToUnits(raw) else profile.valueInCurrentUnitsDetect(raw)

    private fun mgdl(key: UnitDoubleKey, raw: Double): Double? {
        if (!raw.isFinite()) return null
        val number = if (raw < key.minMgdl) raw * Constants.MMOLL_TO_MGDL else raw
        return number.takeIf { it.isFinite() && it.roundToInt() in key.minMgdl..key.maxMgdl }
    }

    private fun ordered(bottom: Double, top: Double): Boolean =
        bottom.roundToInt() < top.roundToInt() &&
            (bottom * Constants.MGDL_TO_MMOLL * 10).roundToInt() < (top * Constants.MGDL_TO_MMOLL * 10).roundToInt()

    /** Validate the resulting pair, including a stored counterpart on a single-key edit.
     * Apply the high mark first when moving the whole range above the existing range. */
    fun plan(changes: Map<UnitDoubleKey, Double>, current: (UnitDoubleKey) -> Double): List<UnitDoubleKey>? {
        if (changes.isEmpty()) return emptyList()
        val oldHigh = current(high)
        val bottom = mgdl(low, changes[low] ?: current(low)) ?: return null
        val top = mgdl(high, changes[high] ?: oldHigh) ?: return null
        if (!ordered(bottom, top)) return null
        val highFirst = mgdl(high, oldHigh)?.let { !ordered(bottom, it) } ?: false
        return (if (highFirst) listOf(high, low) else listOf(low, high)).filter { it in changes }
    }

    /** Apply only after the caller has resolved ownership and dropped stale versions. */
    fun applyRemote(preferences: Preferences, changes: Map<UnitDoubleKey, Pair<Double, Long>>): Boolean {
        val order = plan(changes.mapValues { it.value.first }, preferences::getRaw) ?: return false
        for (key in order) {
            val (value, version) = changes.getValue(key)
            preferences.putRemote(key, value, version)
        }
        return true
    }
}
