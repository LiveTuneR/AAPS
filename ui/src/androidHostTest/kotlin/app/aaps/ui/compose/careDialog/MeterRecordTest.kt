package app.aaps.ui.compose.careDialog

import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MeterRecordTest {
    private val mg = byteArrayOf(3, 5, 0, 0xea.toByte(), 7, 12, 24, 23, 45, 59, 30, 0, 123, 0xb0.toByte(), 0x11)
    private val success = byteArrayOf(6,0,1,1)
    private fun ByteArray.at(i: Int, n: Int) = copyOf().apply { this[i] = n.toByte() }

    @Test fun requiresAckAndIndicationAndHandlesDisconnectWithoutPublishingPartialSamples() = runTest {
        fun notification(id: String, data: ByteArray) =
            MeterEvent.Notification(UUID.fromString("0000$id-0000-1000-8000-00805f9b34fb"), data)
        val sample = notification("2a18", mg)
        val complete = notification("2a52", success)
        val ack = MeterEvent.Requested
        suspend fun sequence(vararg packets: MeterEvent): MeterResult {
            val channel = Channel<MeterEvent>(16)
            packets.forEach { channel.send(it) }
            channel.close()
            return collectMeterReport(channel)
        }
        assertTrue(sequence(ack, sample, complete) is MeterResult.Read)
        assertTrue(sequence(sample, complete, ack) is MeterResult.Read)
        assertEquals(MeterResult.Failed, sequence(sample, complete))
        assertEquals(MeterResult.Failed, sequence(ack, sample))
        assertEquals(MeterResult.Failed, sequence(ack, sample, ack, complete))
        assertEquals(MeterResult.Failed, sequence(ack, notification("2a19",mg), complete))
        assertNull(withTimeoutOrNull(100L) { collectMeterReport(Channel<MeterEvent>()) })
    }

    @Test fun preservesOriginalUnitsAndClockAcrossMidnight() {
        val a = requireNotNull(parseMeasurement(mg))
        assertEquals("123", a.value.toPlainString())
        assertFalse(a.mmol)
        assertEquals(LocalDateTime.of(2026,12,25,0,15,59), a.local)
        val b = requireNotNull(parseMeasurement(mg.at(0,7).at(10,-30).at(11,-1).at(12,61).at(13,0xc0).at(14,0x12)))
        assertTrue(b.mmol)
        assertEquals("6.1", b.value.toPlainString())
        assertEquals(LocalDateTime.of(2026,12,24,23,15,59), b.local)
    }

    @Test fun rejectsBrokenOrNonPatientRecordsAndAnySensorError() {
        for (size in mg.indices) assertNull(parseMeasurement(mg.copyOf(size)))
        for (p in listOf(mg.at(0,1),mg.at(0,0x23),mg.at(5,13),mg.at(6,0),mg.at(9,60),mg.at(11,99),
            mg.at(14,0xfa),mg.at(14,0x1a),mg.at(12,0xff).at(13,0xb7),mg.at(12,0).at(13,0xb8),
            mg.at(12,0).at(13,0xb0),mg.at(13,0),mg.at(0,11)+byteArrayOf(1,0))) assertNull(parseMeasurement(p))
        assertNotNull(parseMeasurement(mg.at(0,11)+byteArrayOf(0,0)))
    }

    @Test fun onlyASuccessForTheSameProcedureShowsTheValue() {
        fun result(bytes: ByteArray) = MeterReport().apply { sample(mg) }.finish(bytes)
        assertEquals(MeterResult.NoRecords, MeterReport().finish(success.at(3,6)))
        assertEquals(MeterResult.Ambiguous, MeterReport().finish(success))
        assertEquals(MeterResult.Failed, result(success.at(2,2)))
        assertEquals(MeterResult.Failed, result(success.copyOf(3)))
        assertEquals(MeterResult.Unsupported, result(success.at(3,4)))
        assertEquals(MeterResult.Ambiguous, result(success.at(3,6)))
        assertEquals(MeterResult.Read(requireNotNull(parseMeasurement(mg))), result(success))
    }

    @Test fun handlesIdenticalDuplicatesAndRejectsConflictingReplays() {
        fun pair(second: ByteArray) = MeterReport().apply { sample(mg); sample(second) }.finish(success)
        assertTrue(pair(mg) is MeterResult.Read)
        assertEquals(MeterResult.Ambiguous,pair(mg.at(12,100)))
        assertEquals(MeterResult.Ambiguous,pair(mg.at(1,6).at(8,44)))
        assertEquals(MeterResult.Ambiguous,pair(mg.at(1,20).at(8,46)))
        val extra = mg.at(0,2).at(1,6).at(8,46).filterIndexed { i,_ -> i != 10 && i != 11 }.toByteArray()
        assertNull(parseMeasurement(extra))
        val r = pair(extra) as MeterResult.Read
        assertEquals(6,r.record.sequence)
        assertEquals(30,r.record.offsetMinutes)
    }

    @Test fun checksCorrespondingContextSequence() {
        val packet = mg.at(0,19)
        assertEquals(MeterResult.Ambiguous,MeterReport().apply { sample(packet) }.finish(success))
        assertEquals(MeterResult.Ambiguous,MeterReport().apply { sample(packet); context(byteArrayOf(0,4,0)) }.finish(success))
        assertTrue(MeterReport().apply { sample(packet); context(byteArrayOf(0,5,0)) }.finish(success) is MeterResult.Read)
    }
}
