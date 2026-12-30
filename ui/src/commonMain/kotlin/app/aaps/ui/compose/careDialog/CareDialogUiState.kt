package app.aaps.ui.compose.careDialog

import androidx.compose.runtime.Immutable
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.TE

@Immutable
data class CareDialogUiState(
    val eventType: CareportalEventType = CareportalEventType.BGCHECK,

    // BG section (visible for BGCHECK, QUESTION, ANNOUNCEMENT)
    val meterType: TE.MeterType = TE.MeterType.FINGER,
    val bgValue: Double = 0.0,

    // Duration section (visible for NOTE, EXERCISE)
    val duration: Double = 0.0,

    // Notes section
    val notes: String = "",

    // Date/Time (always visible). The time the dialog opened, and the offset from it in minutes.
    val eventTime: Long = 0L,
    val eventTimeOriginal: Long = 0L,
    val timeOffsetMinutes: Int = 0,
    val plannedSensorEnd: Long? = null,

    // Config values
    val glucoseUnits: GlucoseUnit = GlucoseUnit.MGDL,
    val showNotesFromPreferences: Boolean = false,
    val siteRotationManageCgm: Boolean = false,

    // Site rotation (visible for SENSOR_INSERT when siteRotationManageCgm enabled)
    val siteLocation: TE.Location = TE.Location.NONE,
    val siteArrow: TE.Arrow = TE.Arrow.NONE,
    val lastSiteLocationString: String? = null,
    val selectedSiteLocationString: String? = null,
    val siteRotationEntries: List<TE> = emptyList()
)

val CareDialogUiState.eventTimeChanged: Boolean
    get() = eventTime != eventTimeOriginal

val CareDialogUiState.plannedSensorDurationMinutes: Int?
    get() {
        val end = plannedSensorEnd ?: return null
        if (eventType != CareportalEventType.SENSOR_INSERT || eventTime < 0L || end <= eventTime) return null
        return ((end - eventTime) / 60_000L).takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()
    }

val CareDialogUiState.sensorPlanValid: Boolean
    get() = plannedSensorEnd == null || plannedSensorDurationMinutes != null

fun TE.sensorPlanEnd(): Long? =
    if (type == TE.Type.SENSOR_CHANGE && isValid && timestamp >= 0L && duration > 0L &&
        duration <= Int.MAX_VALUE * 60_000L && timestamp <= Long.MAX_VALUE - duration) timestamp + duration else null

/** BG section visible for BGCHECK, QUESTION, ANNOUNCEMENT */
val CareDialogUiState.showBgSection: Boolean
    get() = eventType in setOf(
        CareportalEventType.BGCHECK,
        CareportalEventType.QUESTION,
        CareportalEventType.ANNOUNCEMENT
    )

/** A BG check is about the BG. With a question or an announcement the BG only comes along. */
val CareDialogUiState.bgIsPrimary: Boolean
    get() = eventType == CareportalEventType.BGCHECK

/** Duration section visible for NOTE, EXERCISE */
val CareDialogUiState.showDurationSection: Boolean
    get() = eventType in setOf(
        CareportalEventType.NOTE,
        CareportalEventType.EXERCISE
    )

/** Site rotation section visible for SENSOR_INSERT when CGM site rotation is enabled */
val CareDialogUiState.showSiteRotationSection: Boolean
    get() = eventType == CareportalEventType.SENSOR_INSERT && siteRotationManageCgm

/** Notes always visible for NOTE, QUESTION, ANNOUNCEMENT, EXERCISE (independent of prefs) */
val CareDialogUiState.showNotesSection: Boolean
    get() = eventType in setOf(
        CareportalEventType.NOTE,
        CareportalEventType.QUESTION,
        CareportalEventType.ANNOUNCEMENT,
        CareportalEventType.EXERCISE
    ) || showNotesFromPreferences
