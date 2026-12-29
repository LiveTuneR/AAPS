package app.aaps.database.transactions

import app.aaps.database.DelegatedAppDatabase
import app.aaps.database.daos.GlucoseValueDao
import app.aaps.database.entities.GlucoseValue
import app.aaps.database.entities.embedments.InterfaceIDs
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*

class CgmHistoryMergeTest {
    private val dao = mock<GlucoseValueDao>()
    private val db = mock<DelegatedAppDatabase>().also { whenever(it.glucoseValueDao).thenReturn(dao) }
    private val sensor = GlucoseValue.SourceSensor.AIDEX
    private fun reading(at: Long, value: Double, id: String? = null) = GlucoseValue(
        timestamp = at, value = value, raw = null, noise = null, trendArrow = GlucoseValue.TrendArrow.FLAT,
        sourceSensor = sensor, interfaceIDs_backing = InterfaceIDs(nightscoutId = id)
    )

    @Test fun anEchoCannotOverwriteLocalCorrectionsOrReviveDeletedValues() = runTest {
        val corrected = reading(1000, 112.0, "same")
        val removed = reading(2000, 114.0).copy(isValid = false)
        val missing = reading(3000, 117.0, "new")
        whenever(dao.findByTimestampAndSensor(1000, sensor)).thenReturn(corrected)
        whenever(dao.findByTimestampAndSensor(2000, sensor)).thenReturn(removed)
        val result = CgmSourceTransaction(
            listOf(reading(1000, 144.0, "same"), reading(2000, 114.0, "old"), missing),
            emptyList(), null, fillGapsOnly = true
        ).also { it.database = db }.run()
        assertThat(result.historyConflicts).isEqualTo(2)
        assertThat(result.inserted).containsExactly(missing)
        assertThat(result.updated).isEmpty()
        assertThat(removed.isValid).isFalse()
        verify(dao, never()).updateExistingEntry(any())
    }

    @Test fun exactEchoMayAttachAnIdAndCurrentSourceMayCorrectTheValue() = runTest {
        val current = reading(1000, 112.0)
        whenever(dao.findByTimestampAndSensor(1000, sensor)).thenReturn(current)
        val history = CgmSourceTransaction(listOf(reading(1000,112.0,"id")), emptyList(), null, fillGapsOnly = true)
            .also { it.database = db }.run()
        assertThat(history.updatedNsId).hasSize(1)
        assertThat(current.interfaceIDs.nightscoutId).isEqualTo("id")
        val live = CgmSourceTransaction(listOf(reading(1000,114.0)), emptyList(), null)
            .also { it.database = db }.run()
        assertThat(live.updated.single().value).isEqualTo(114.0)
        assertThat(live.updated.single().interfaceIDs.nightscoutId).isEqualTo("id")
    }
}
