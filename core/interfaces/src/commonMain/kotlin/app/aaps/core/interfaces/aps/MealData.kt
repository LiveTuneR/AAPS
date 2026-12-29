package app.aaps.core.interfaces.aps

import kotlinx.serialization.Serializable

@Serializable
data class MealData(

    var carbs: Double = 0.0,
    var mealCOB: Double = 0.0,
    var slopeFromMaxDeviation: Double = 0.0,
    var slopeFromMinDeviation: Double = 999.0,
    var lastBolusTime: Long = 0,
    var lastCarbTime: Long = 0L,
    var usedMinCarbsImpact: Double = 0.0
) {
    /** Timestamp of the actual autosens row supplying COB. Read-only diagnostics after calculation.
     * Absent from the persisted meal, data-class equality and algorithm inputs. */
    @kotlinx.serialization.Transient
    var cobRowAt: Long? = null
}

/** Both timestamps must come from the same calculation, never from a later graph refresh. */
data class MealInputTiming(val cgmAt: Long, val cobAt: Long) {
    val differenceMs: Long get() = cgmAt - cobAt
}

fun APSResult.mealInputTiming(): MealInputTiming? {
    if (stoppedEarly) return null
    val at = date
    val sensor = glucoseStatus?.date?.takeIf { it in 1..at } ?: return null
    val row = mealData?.cobRowAt?.takeIf { it in 1..at } ?: return null
    return MealInputTiming(sensor, row)
}
