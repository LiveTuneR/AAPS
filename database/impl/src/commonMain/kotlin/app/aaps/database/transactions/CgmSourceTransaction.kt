package app.aaps.database.transactions

import app.aaps.database.entities.GlucoseValue
import app.aaps.database.entities.TherapyEvent
import app.aaps.database.entities.data.GlucoseUnit

/**
 * Inserts data from a CGM source into the database
 */
class CgmSourceTransaction(
    private val glucoseValues: List<GlucoseValue>,
    private val calibrations: List<Calibration>,
    private val sensorInsertionTime: Long?,
    private val fillGapsOnly: Boolean = false,
    private val aidexHistoryAfterHead: Boolean = false
) : Transaction<CgmSourceTransaction.TransactionResult>() {

    override suspend fun run(): TransactionResult {
        val result = TransactionResult()
        // The AiDEX receiver batches a new live reading followed by older insert-only
        // gap fills. Recheck the head in this transaction, including retries after a crash.
        val head = if (aidexHistoryAfterHead) glucoseValues.firstOrNull() else null
        val newerHead = head != null && head.isValid && head.referenceId == null &&
            head.sourceSensor == GlucoseValue.SourceSensor.AIDEX &&
            head.timestamp > (database.glucoseValueDao.getLast()?.timestamp ?: 0L)
        glucoseValues.forEachIndexed { index, glucoseValue ->
            val repair = head != null && index != 0
            if (repair && (head == null || !newerHead || result.inserted.firstOrNull() !== head ||
                    glucoseValue.sourceSensor != head.sourceSensor || glucoseValue.timestamp >= head.timestamp ||
                    !glucoseValue.isValid || glucoseValue.referenceId != null)) return@forEachIndexed
            if (repair) result.historyHandled.add(glucoseValue.timestamp)
            val current = database.glucoseValueDao.findByTimestampAndSensor(glucoseValue.timestamp, glucoseValue.sourceSensor)
            if (repair && current != null) {
                if (!current.contentEqualsTo(glucoseValue)) result.historyConflicts++
                return@forEachIndexed
            }
            // Compare inside the transaction. An incoming full-sync page can be older than a
            // correction already committed by the local sensor, even for the same NS id.
            if (fillGapsOnly && current != null && !current.contentEqualsTo(glucoseValue)) {
                result.historyConflicts++
                return@forEachIndexed
            }
            // if nsId is not provided in new record, copy from current if exists
            if (glucoseValue.interfaceIDs.nightscoutId == null)
                current?.let { existing -> glucoseValue.interfaceIDs.nightscoutId = existing.interfaceIDs.nightscoutId }
            // preserve invalidated status (user may delete record in UI)
            current?.let { existing -> glucoseValue.isValid = existing.isValid }
            when {
                // new record, create new
                current == null                                                                             -> {
                    database.glucoseValueDao.insertNewEntry(glucoseValue)
                    result.inserted.add(glucoseValue)
                }
                // different record, update
                !current.contentEqualsTo(glucoseValue)                                                      -> {
                    glucoseValue.id = current.id
                    database.glucoseValueDao.updateExistingEntry(glucoseValue)
                    result.updated.add(glucoseValue)
                }
                // update NS id if didn't exist and now provided
                current.interfaceIDs.nightscoutId == null && glucoseValue.interfaceIDs.nightscoutId != null -> {
                    current.interfaceIDs.nightscoutId = glucoseValue.interfaceIDs.nightscoutId
                    database.glucoseValueDao.updateExistingEntry(current)
                    result.updatedNsId.add(glucoseValue)
                }
            }
        }
        calibrations.forEach {
            if (database.therapyEventDao.findByTimestamp(TherapyEvent.Type.FINGER_STICK_BG_VALUE, it.timestamp) == null) {
                val therapyEvent = TherapyEvent(
                    timestamp = it.timestamp,
                    type = TherapyEvent.Type.FINGER_STICK_BG_VALUE,
                    glucose = it.value,
                    glucoseUnit = it.glucoseUnit
                )
                database.therapyEventDao.insertNewEntry(therapyEvent)
                result.calibrationsInserted.add(therapyEvent)
            }
        }
        sensorInsertionTime?.let {
            if (database.therapyEventDao.findByTimestamp(TherapyEvent.Type.SENSOR_CHANGE, it) == null) {
                val location = null
                val therapyEvent = TherapyEvent(
                    timestamp = it,
                    type = TherapyEvent.Type.SENSOR_CHANGE,
                    glucoseUnit = GlucoseUnit.MGDL,
                    location = location
                )
                database.therapyEventDao.insertNewEntry(therapyEvent)
                result.sensorInsertionsInserted.add(therapyEvent)
            }
        }
        return result
    }

    data class Calibration(
        val timestamp: Long,
        val value: Double,
        val glucoseUnit: GlucoseUnit
    )

    class TransactionResult {
        var historyConflicts: Int = 0
        val historyHandled = mutableListOf<Long>()

        val inserted = mutableListOf<GlucoseValue>()
        val updated = mutableListOf<GlucoseValue>()
        val updatedNsId = mutableListOf<GlucoseValue>()

        val calibrationsInserted = mutableListOf<TherapyEvent>()
        val sensorInsertionsInserted = mutableListOf<TherapyEvent>()

        fun all(): MutableList<GlucoseValue> =
            mutableListOf<GlucoseValue>().also { result ->
                result.addAll(inserted)
                result.addAll(updated)
            }
    }
}
