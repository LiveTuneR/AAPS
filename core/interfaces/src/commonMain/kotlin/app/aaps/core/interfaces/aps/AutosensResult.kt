package app.aaps.core.interfaces.aps

import kotlinx.serialization.Serializable

@Serializable
data class AutosensResult(

    //default values to show when autosens algorithm is not called
    var ratio: Double = 1.0,
    var carbsAbsorbed: Double = 0.0,
    var sensResult: String = "autosens not available",
    var pastSensitivity: String = "",
    var ratioLimit: String = "",
    // Dynamic sensitivity
    // insulin within last24h/average7days
    var ratioFromTdd: Double = 1.0,
    // carbs within last24h/average7days
    var ratioFromCarbs: Double = 1.0,
    // A malformed local observation must never be treated as a valid 100% reading.
    // It is retained on copy for the current graph pass and never exported as an APS decision.
    @kotlinx.serialization.Transient val invalidInput: Boolean = false
) {
    /** A view of the inputs only. Never persisted, copied into a restored result, or used to select a ratio. */
    @kotlinx.serialization.Transient
    var windowReview: OrefWindowReview? = null
}

data class OrefWindowReview(
    val at: Long,
    val rows: Int,
    val irregularIntervals: Int,
    val selectedHours: Int,
    val eightHours: OrefMedianReview?,
    val day: OrefMedianReview?
)

/** Counts are before padding. A review is only needed when the nominal capacity was exceeded. */
data class OrefMedianReview(
    val count: Int,
    val capacity: Int,
    val previousMedian: Double,
    val boundedMedian: Double
)
