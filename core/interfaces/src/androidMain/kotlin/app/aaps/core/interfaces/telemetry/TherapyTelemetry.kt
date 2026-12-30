package app.aaps.core.interfaces.telemetry

import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File

enum class TherapyEventType {
    PROCESS_START, PROCESS_STOP, CLOCK_CHANGE, CGM, SCHEDULER, CALCULATION, APS_INPUT, APS_DECISION, CONSTRAINT,
    TBR_REQUEST, SMB_REQUEST, PUMP_QUEUE, PUMP_DISPATCH, PUMP_SENT, PUMP_RESULT, HISTORY_RECONCILIATION,
    THERAPY_EVENT, PUMP_STATE, SETTINGS_SNAPSHOT, SETTINGS_CHANGE, ACTIVITY, ERROR, TELEMETRY_STORAGE_PRESSURE,
    ENERGY, CGM_STAGE
}

data class TherapyTelemetryHealth(
    val enabled: Boolean = true,
    val retentionDays: Int = 7,
    val bytesOnDisk: Long = 0,
    val writerDrops: Long = 0,
    val recoveredRecords: Long = 0,
    val corruptedRecords: Long = 0,
    val storagePressure: Boolean = false,
    val uncleanSessions: Long = 0,
    val lastErrorType: String? = null,
    val admissionLatencyP50Ms: Double = 0.0,
    val admissionLatencyP95Ms: Double = 0.0,
    val admissionLatencyP99Ms: Double = 0.0,
    val admissionLatencyMaxMs: Double = 0.0,
    val storeAppendLatencyP50Ms: Double = 0.0,
    val storeAppendLatencyP95Ms: Double = 0.0,
    val storeAppendLatencyP99Ms: Double = 0.0,
    val storeAppendLatencyMaxMs: Double = 0.0,
    val queueDepth: Int = 0,
    val queueHighWater: Int = 0,
    val admissionFailures: Long = 0,
)

interface TherapyTelemetry {
    val health: StateFlow<TherapyTelemetryHealth>
    /** Payload is copied before returning. This never controls dosing or retries a pump command. */
    fun record(type: TherapyEventType, data: JSONObject, generation: Long? = null, correlationId: String? = null)
    fun start()
    /** Process teardown only; cancels diagnostic deadlines and drains accepted writer work. */
    fun stop() { }
    fun setRetentionDays(days: Int)
    suspend fun export(startUtc: Long, endUtc: Long, expectedCgmIntervalMs: Long? = null, review: ReviewFiles = ReviewFiles()): File
}

/** Snapshots prepared on IO, before the telemetry writer is called. No arbitrary attachments. */
data class ReviewFiles(
    val meals: String? = null,
    val apex: String? = null,
    val missingMeals: Boolean = false,
    val missingApex: Boolean = false
)

/** A read-only local journal. Implementations must not query or connect to a pump. */
interface ApexReviewSource {
    fun comparisonCsv(fromUtc: Long, toUtc: Long): String?
}
