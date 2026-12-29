package app.aaps.core.interfaces.aps

/**
 * Facts captured during a single local SMB calculation. Never a source of inputs.
 * No global state, conversion of units, new clock reads or pump/DB access.
 */
data class SmbObservation(
    val minimumMgdl: Double,
    val guardMgdl: Double,
    val eligibleAtStart: Boolean,
    val preventedByForecast: Boolean = false,
    val excessiveDelta: Boolean = false,
    val iobBlocked: Boolean = false,
    val iobLimited: Boolean = false,
    val intervalWaiting: Boolean = false,
    val atSizeLimit: Boolean = false,
    val belowStep: Boolean = false
)
