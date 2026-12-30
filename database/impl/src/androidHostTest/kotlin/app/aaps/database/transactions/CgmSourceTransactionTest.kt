package app.aaps.database.transactions

import app.aaps.database.DelegatedAppDatabase
import app.aaps.database.daos.GlucoseValueDao
import app.aaps.database.daos.TherapyEventDao
import app.aaps.database.entities.GlucoseValue
import app.aaps.database.entities.TherapyEvent
import app.aaps.database.entities.data.GlucoseUnit
import app.aaps.database.entities.embedments.InterfaceIDs
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.verify
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class CgmSourceTransactionTest {

    private lateinit var database: DelegatedAppDatabase
    private lateinit var glucoseValueDao: GlucoseValueDao
    private lateinit var therapyEventDao: TherapyEventDao

    @BeforeEach
    fun setup() {
        glucoseValueDao = mock()
        therapyEventDao = mock()
        database = mock()
        whenever(database.glucoseValueDao).thenReturn(glucoseValueDao)
        whenever(database.therapyEventDao).thenReturn(therapyEventDao)
    }

    @Test
    fun `inserts new glucose value when not found`() = runTest {
        val gv = createGlucoseValue(timestamp = 1000L, value = 120.0)

        whenever(glucoseValueDao.findByTimestampAndSensor(1000L, GlucoseValue.SourceSensor.DEXCOM_G6)).thenReturn(null)

        val transaction = CgmSourceTransaction(listOf(gv), emptyList(), null)
        transaction.database = database
        val result = transaction.run()

        assertThat(result.inserted).hasSize(1)
        assertThat(result.updated).isEmpty()

        verify(glucoseValueDao).insertNewEntry(gv)
    }

    @Test
    fun `updates glucose value when content changes`() = runTest {
        val gv = createGlucoseValue(timestamp = 1000L, value = 130.0)
        val existing = createGlucoseValue(timestamp = 1000L, value = 120.0)

        whenever(glucoseValueDao.findByTimestampAndSensor(1000L, GlucoseValue.SourceSensor.DEXCOM_G6)).thenReturn(existing)

        val transaction = CgmSourceTransaction(listOf(gv), emptyList(), null)
        transaction.database = database
        val result = transaction.run()

        assertThat(result.updated).hasSize(1)
        assertThat(result.inserted).isEmpty()

        verify(glucoseValueDao).updateExistingEntry(gv)
    }

    @Test
    fun `updates nsId when provided but not present in existing`() = runTest {
        val gv = createGlucoseValue(timestamp = 1000L, value = 120.0, nsId = "ns-123")
        val existing = createGlucoseValue(timestamp = 1000L, value = 120.0, nsId = null)

        whenever(glucoseValueDao.findByTimestampAndSensor(1000L, GlucoseValue.SourceSensor.DEXCOM_G6)).thenReturn(existing)

        val transaction = CgmSourceTransaction(listOf(gv), emptyList(), null)
        transaction.database = database
        val result = transaction.run()

        assertThat(result.updatedNsId).hasSize(1)
        assertThat(existing.interfaceIDs.nightscoutId).isEqualTo("ns-123")

        verify(glucoseValueDao).updateExistingEntry(existing)
    }

    @Test
    fun `preserves nsId from existing when not provided in new`() = runTest {
        val gv = createGlucoseValue(timestamp = 1000L, value = 120.0, nsId = null)
        val existing = createGlucoseValue(timestamp = 1000L, value = 120.0, nsId = "ns-123")

        whenever(glucoseValueDao.findByTimestampAndSensor(1000L, GlucoseValue.SourceSensor.DEXCOM_G6)).thenReturn(existing)

        val transaction = CgmSourceTransaction(listOf(gv), emptyList(), null)
        transaction.database = database
        transaction.run()

        assertThat(gv.interfaceIDs.nightscoutId).isEqualTo("ns-123")
    }

    @Test
    fun `preserves invalid status from existing`() = runTest {
        val gv = createGlucoseValue(timestamp = 1000L, value = 120.0, isValid = true)
        val existing = createGlucoseValue(timestamp = 1000L, value = 120.0, isValid = false)

        whenever(glucoseValueDao.findByTimestampAndSensor(1000L, GlucoseValue.SourceSensor.DEXCOM_G6)).thenReturn(existing)

        val transaction = CgmSourceTransaction(listOf(gv), emptyList(), null)
        transaction.database = database
        transaction.run()

        assertThat(gv.isValid).isFalse()
    }

    @Test
    fun `inserts calibration as therapy event`() = runTest {
        val calibration = CgmSourceTransaction.Calibration(
            timestamp = 2000L,
            value = 110.0,
            glucoseUnit = GlucoseUnit.MGDL
        )

        whenever(therapyEventDao.findByTimestamp(TherapyEvent.Type.FINGER_STICK_BG_VALUE, 2000L)).thenReturn(null)

        val transaction = CgmSourceTransaction(emptyList(), listOf(calibration), null)
        transaction.database = database
        val result = transaction.run()

        assertThat(result.calibrationsInserted).hasSize(1)
        assertThat(result.calibrationsInserted[0].glucose).isEqualTo(110.0)

        verify(therapyEventDao).insertNewEntry(result.calibrationsInserted[0])
    }

    @Test
    fun `does not insert calibration if already exists`() = runTest {
        val calibration = CgmSourceTransaction.Calibration(
            timestamp = 2000L,
            value = 110.0,
            glucoseUnit = GlucoseUnit.MGDL
        )
        val existingTherapyEvent = createTherapyEvent(timestamp = 2000L, type = TherapyEvent.Type.FINGER_STICK_BG_VALUE)

        whenever(therapyEventDao.findByTimestamp(TherapyEvent.Type.FINGER_STICK_BG_VALUE, 2000L)).thenReturn(existingTherapyEvent)

        val transaction = CgmSourceTransaction(emptyList(), listOf(calibration), null)
        transaction.database = database
        val result = transaction.run()

        assertThat(result.calibrationsInserted).isEmpty()
    }

    @Test
    fun `inserts sensor insertion as therapy event`() = runTest {
        val sensorInsertionTime = 3000L

        whenever(therapyEventDao.findByTimestamp(TherapyEvent.Type.SENSOR_CHANGE, 3000L)).thenReturn(null)

        val transaction = CgmSourceTransaction(emptyList(), emptyList(), sensorInsertionTime)
        transaction.database = database
        val result = transaction.run()

        assertThat(result.sensorInsertionsInserted).hasSize(1)
        assertThat(result.sensorInsertionsInserted[0].timestamp).isEqualTo(3000L)

        verify(therapyEventDao).insertNewEntry(result.sensorInsertionsInserted[0])
    }

    @Test
    fun `does not insert sensor insertion if already exists`() = runTest {
        val sensorInsertionTime = 3000L
        val existingTherapyEvent = createTherapyEvent(timestamp = 3000L, type = TherapyEvent.Type.SENSOR_CHANGE)

        whenever(therapyEventDao.findByTimestamp(TherapyEvent.Type.SENSOR_CHANGE, 3000L)).thenReturn(existingTherapyEvent)

        val transaction = CgmSourceTransaction(emptyList(), emptyList(), sensorInsertionTime)
        transaction.database = database
        val result = transaction.run()

        assertThat(result.sensorInsertionsInserted).isEmpty()
    }

    @Test
    fun `handles multiple glucose values`() = runTest {
        val gv1 = createGlucoseValue(timestamp = 1000L, value = 120.0)
        val gv2 = createGlucoseValue(timestamp = 2000L, value = 125.0)

        whenever(glucoseValueDao.findByTimestampAndSensor(1000L, GlucoseValue.SourceSensor.DEXCOM_G6)).thenReturn(null)
        whenever(glucoseValueDao.findByTimestampAndSensor(2000L, GlucoseValue.SourceSensor.DEXCOM_G6)).thenReturn(null)

        val transaction = CgmSourceTransaction(listOf(gv1, gv2), emptyList(), null)
        transaction.database = database
        val result = transaction.run()

        assertThat(result.inserted).hasSize(2)
        assertThat(result.all()).hasSize(2)
    }

    @Test
    fun `older AiDEX records are inserted by their own timestamps and exact repeats are ignored`() = runTest {
        val now = 1_700_000_000_000L
        val times = listOf(now, now - 405 * 60_000L, now - 60_000L)
        fun sample(time: Long) = createGlucoseValue(time, 120.0).copy(
            sourceSensor = GlucoseValue.SourceSensor.AIDEX,
            trendArrow = GlucoseValue.TrendArrow.NONE
        )
        for (time in times) {
            val row = sample(time)
            val inserted = CgmSourceTransaction(listOf(row), emptyList(), null).also { it.database = database }.run()
            assertThat(inserted.inserted.single().timestamp).isEqualTo(time)
            whenever(glucoseValueDao.findByTimestampAndSensor(time, GlucoseValue.SourceSensor.AIDEX)).thenReturn(row)
            val repeated = CgmSourceTransaction(listOf(sample(time)), emptyList(), null).also { it.database = database }.run()
            assertThat(repeated.all()).isEmpty()
            verify(glucoseValueDao).insertNewEntry(row)
        }
    }

    @Test
    fun onlyANewHeadCanCommitRepairsAndConflictsStayUntouched() = runTest {
        fun sample(t: Long) = createGlucoseValue(t, 125.0).copy(sourceSensor = GlucoseValue.SourceSensor.AIDEX)
        val head = sample(600_000L)
        val missing = sample(540_000L)
        val existing = sample(480_000L).copy(value = 130.0)
        val deleted = sample(420_000L).copy(isValid = false)
        whenever(glucoseValueDao.getLast()).thenReturn(existing)
        whenever(glucoseValueDao.findByTimestampAndSensor(existing.timestamp, existing.sourceSensor)).thenReturn(existing)
        whenever(glucoseValueDao.findByTimestampAndSensor(deleted.timestamp, deleted.sourceSensor)).thenReturn(deleted)
        val batch = listOf(head, missing, sample(existing.timestamp), sample(deleted.timestamp), sample(660_000L))
        suspend fun runBatch() = CgmSourceTransaction(batch, emptyList(), null, aidexHistoryAfterHead = true)
            .also { it.database = database }.run()
        val first = runBatch()
        assertThat(first.inserted).containsExactly(head, missing).inOrder()
        assertThat(first.updated).isEmpty()
        assertThat(first.historyHandled).containsExactly(missing.timestamp, existing.timestamp, deleted.timestamp)
        whenever(glucoseValueDao.getLast()).thenReturn(head)
        whenever(glucoseValueDao.findByTimestampAndSensor(head.timestamp, head.sourceSensor)).thenReturn(head)
        val retry = runBatch()
        assertThat(retry.all()).isEmpty()
        assertThat(retry.historyHandled).isEmpty()
        verify(glucoseValueDao).insertNewEntry(missing)
    }

    @Test
    fun aDeletedHeadCannotReleaseHistory() = runTest {
        val gv = createGlucoseValue(600_000L, 123.0).copy(sourceSensor = GlucoseValue.SourceSensor.AIDEX)
        whenever(glucoseValueDao.findByTimestampAndSensor(gv.timestamp, gv.sourceSensor)).thenReturn(gv.copy(isValid=false))
        val result = CgmSourceTransaction(listOf(gv, gv.copy(timestamp = 540_000L)), emptyList(), null,
            aidexHistoryAfterHead = true).also { it.database = database }.run()
        assertThat(result.historyHandled).isEmpty()
        assertThat(result.inserted).isEmpty()
    }

    private fun createGlucoseValue(
        timestamp: Long,
        value: Double,
        nsId: String? = null,
        isValid: Boolean = true
    ): GlucoseValue = GlucoseValue(
        timestamp = timestamp,
        value = value,
        raw = value,
        noise = null,
        trendArrow = GlucoseValue.TrendArrow.FLAT,
        sourceSensor = GlucoseValue.SourceSensor.DEXCOM_G6,
        isValid = isValid,
        interfaceIDs_backing = InterfaceIDs(nightscoutId = nsId)
    )

    private fun createTherapyEvent(
        timestamp: Long,
        type: TherapyEvent.Type
    ): TherapyEvent = TherapyEvent(
        timestamp = timestamp,
        type = type,
        glucoseUnit = GlucoseUnit.MGDL,
        interfaceIDs_backing = InterfaceIDs()
    )
}
