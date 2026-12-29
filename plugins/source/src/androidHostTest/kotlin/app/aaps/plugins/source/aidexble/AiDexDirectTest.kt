package app.aaps.plugins.source.aidexble

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tk.glucodata.drivers.aidex.native.crypto.Crc16CcittFalse
import java.time.Instant
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class AiDexDirectTest {
    private val start = Instant.parse("2026-12-24T21:00:00Z").toEpochMilli()
    private val now = start + 121 * MINUTE_MS
    private val stamp = byteArrayOf(0xea.toByte(), 0x07, 12, 25, 0, 0, 0, 12, 0)
    private fun packet(vararg values: Int): ByteArray = Crc16CcittFalse.makeCommand(values.first(), *values.drop(1).toIntArray())
    private fun live(offset: Int = 120, glucose: Int = 131, op: Int = 0xa1): ByteArray =
        packet(op, 0, 0, 0, offset and 255, offset shr 8, glucose and 255, glucose shr 8, 0, 0, 0, 0, 0, 0, 0)
    private val range = packet(0x22, 0, 0, 0, 117, 0, 120, 0)
    private val info = packet(0x10, 0, 0, 1, 0, 2, 0, 10, 0, 65, 66, 67, 68, 0, 0, 0, 0)

    @Test fun startUsesTheTransmitterOffsetAndNeverReceiverTime() {
        assertThat(sessionStart(stamp, now)).isEqualTo(start)
        assertThat(sessionStart(stamp, start - 1)).isNull()
        assertThat(sessionStart(stamp.copyOf(7), now)).isNull()
        assertThat(sessionStart(ByteArray(9), now)).isNull()
        assertThat(sessionStart(stamp.clone().apply { this[2] = 2; this[3] = 31 }, now)).isNull()
        assertThat(sessionStart(stamp.clone().apply { this[7] = -128 }, now)).isNull()
        assertThat(sessionStart(stamp.clone().apply { this[8] = 0xff.toByte() }, now)).isNull()
    }

    @Test fun unknownOpcodesBadChecksumsAndSentinelsNeverReturnGlucose() {
        assertThat(livePoint(live())).isEqualTo(SensorMinute(120, 131.0))
        assertThat(livePoint(live(121, 264, 0xd2))).isEqualTo(SensorMinute(121, 132.0))
        assertThat(livePoint(live(op = 1))).isNull()
        assertThat(livePoint(live(glucose = 1023))).isNull()
        assertThat(livePoint(live().apply { this[5] = 9 })).isNull()
        assertThat(livePoint(ByteArray(5))).isNull()
    }

    @Test fun historyDropsTrailerAndNeverOverwritesTheLiveMinute() {
        assertThat(historyBounds(range, 120, 0)).isEqualTo(117..119)
        assertThat(historyBounds(range, 120, 118)).isEqualTo(118..119)
        assertThat(historyBounds(range, 120, 120)!!.isEmpty()).isTrue()
        val page = packet(0x23, 0, 117, 0, 111, 0, 112, 0, 113, 0, 222, 0)
        val parsed = historyPage(page, 117, 119)!!
        assertThat(parsed.points.map { it.mgdl }).containsExactly(111.0, 112.0, 113.0).inOrder()
        assertThat(historyPage(page, 118, 119)).isNull()
        assertThat(historyPage(page.copyOf(page.size - 1), 117, 119)).isNull()
        assertThat(historyPage(page.clone().apply { this[3] = 4 }, 117, 119)).isNull()
        assertThat(historyPage(packet(0x23, 0, 117, 0, 255, 3, 92, 4), 117, 119)!!.points).isEmpty()
        assertThat(historyBounds(range.clone().apply { this[4] = 7 }, 120, 0)).isNull()
        assertThat(historyBounds(packet(0x22, 0, 0, 0, 0, 0, 0xff, 0x7f), 4000, 0)).isEqualTo(2560..3999)
    }

    @Test fun futureDelayedDuplicateAndReorderedFramesCannotBecomeLive() = runTest {
        val rows = mutableListOf<GV>()
        val t = AiDexTimeline(start, { now }) { page, history -> check(!history); rows.addAll(page) }
        assertThat(t.live(SensorMinute(122, 102.0))).isFalse()
        assertThat(t.live(SensorMinute(95, 102.0))).isFalse()
        assertThat(t.live(SensorMinute(120, 110.0))).isTrue()
        assertThat(t.live(SensorMinute(120, 110.0))).isFalse()
        assertThat(t.live(SensorMinute(119, 105.0))).isFalse()
        assertThat(rows.single().timestamp).isEqualTo(start + 120 * MINUTE_MS)
        assertThat(rows.single().sourceSensor).isEqualTo(SourceSensor.AIDEX_X)
        assertThat(rows.single().trendArrow).isEqualTo(TrendArrow.NONE)
    }

    @Test fun databaseErrorsCannotAdvanceACheckpointOrClaimRecovery() = runTest {
        var fail = true
        val t = AiDexTimeline(start, { now }) { _, _ -> if (fail) error("test") }
        val point = SensorMinute(120, 131.0)
        assertThat(runCatching { t.live(point) }.isFailure).isTrue()
        assertThat(t.lastLive).isNull()
        fail = false
        t.live(point)
        val page = HistoryPage(listOf(SensorMinute(119, 126.0)), 120)
        fail = true
        assertThat(runCatching { t.page(page, 119, 119) }.isFailure).isTrue()
        assertThat(t.through).isEqualTo(-1)
        assertThat(t.recovered).isEqualTo(0)
        fail = false
        assertThat(t.page(page, 119, 119)).isTrue()
        assertThat(t.page(page, 119, 119)).isFalse()
        assertThat(t.recovered).isEqualTo(1)
        assertThat(t.lastLive).isEqualTo(point)
    }

    @Test fun stoppedOrDifferentTransmitterCannotInheritHistory() {
        assertThat(nextMinute("$start:123", start)).isEqualTo(124)
        assertThat(nextMinute("$start:123", start + 1000)).isEqualTo(0)
        assertThat(nextMinute("$start:-5", start)).isEqualTo(0)
        assertThat(nextMinute("not a cursor", start)).isEqualTo(0)
        assertThat(isSelectedSensor("AiDEX-AB12345", "AB12345")).isTrue()
        assertThat(isSelectedSensor("AiDEX-AB12345", "AB12")).isFalse()
        assertThat(isSelectedSensor("AiDEX-AB12344", "AB12345")).isFalse()
        assertThat(DirectSensorKey.entries.all { !it.exportable && it.sync == null }).isTrue()
        assertThat((0..7).map(::retryDelay)).containsExactly(15000L, 30000L, 60000L, 120000L, 300000L, 300000L, 300000L, 300000L).inOrder()
    }

    @Test fun alreadyStoredReadingsRemainUntouched() {
        val row = SensorMinute(120, 110.0).value(start)
        val older = SensorMinute(119, 113.0).value(start)
        val prior = row.copy(sourceSensor = SourceSensor.AIDEX)
        assertThat(missingMeasurements(listOf(older, row), listOf(prior))).containsExactly(older)
        assertThrows<SensorUnavailable> { missingMeasurements(listOf(row), listOf(prior.copy(value = 130.0))) }
        assertThrows<SensorUnavailable> { missingMeasurements(listOf(row), listOf(prior.copy(isValid = false))) }
        val rounded = prior.copy(timestamp = prior.timestamp - 12_000L, value = 106.0)
        assertThat(missingMeasurements(listOf(older, row), listOf(rounded), history = true)).containsExactly(older)
        assertThat(missingMeasurements(listOf(row), listOf(prior.copy(isValid = false)), history = true)).isEmpty()
        assertThrows<SensorUnavailable> { missingMeasurements(listOf(row), listOf(rounded)) }
    }

    // Only the post-pairing data interface is simulated. No live radio or pairing material.
    private class Fixtures(private val stamp: ByteArray, vararg messages: SensorEvent) : AiDexLink, SensorProtocol {
        val queue = ArrayDeque(messages.toList())
        val requests = mutableListOf<Int>()
        var closes = 0
        override suspend fun pair(link: AiDexLink) = Unit
        override fun event(bytes: ByteArray) = bytes
        override fun infoRequest() = byteArrayOf(0x10)
        override fun rangeRequest() = byteArrayOf(0x22)
        override fun pageRequest(offset: Int) = byteArrayOf(0x23, offset.toByte())
        override suspend fun enable(port: UUID) = Unit
        override suspend fun read(port: UUID): ByteArray {
            check(port == SESSION_TIME)
            return stamp
        }
        override suspend fun write(port: UUID, bytes: ByteArray) {
            check(port == CONTROL_PORT)
            requests.add(bytes.first().toInt())
        }
        override suspend fun receive(): SensorEvent = if (queue.isEmpty()) awaitCancellation() else queue.removeFirst()
        override fun close() { closes++ }
    }

    @Test fun liveBeforeHistoryStopsOnSilenceAndCommitsOnlyOnce() = runTest {
        val f = Fixtures(stamp, SensorEvent(CONTROL_PORT, info), SensorEvent(CONTROL_PORT, range), SensorEvent(DATA_PORT, live()),
            SensorEvent(CONTROL_PORT, range), SensorEvent(CONTROL_PORT, packet(0x23, 0, 117, 0, 90, 0, 100, 0)),
            SensorEvent(CONTROL_PORT, packet(0x23, 0, 119, 0, 112, 0, 215, 0)), SensorEvent(DATA_PORT, live()))
        val rows = mutableListOf<GV>()
        val checkpoints = mutableListOf<Int>()
        val views = mutableListOf<AiDexViewState>()
        val s = AiDexSession(f, f, { now }, { testScheduler.currentTime }, { points, history ->
            assertThat(history).isEqualTo(rows.isNotEmpty())
            rows.addAll(points)
        },
            { views.add(it) }, { 0 }, { _, cursor -> checkpoints.add(cursor) })
        assertThat(runCatching { s.run() }.exceptionOrNull()).isInstanceOf(TimeoutCancellationException::class.java)
        assertThat(f.closes).isEqualTo(2)
        assertThat(rows.map { it.value }).containsExactly(131.0, 90.0, 100.0, 112.0).inOrder()
        assertThat(rows.map { it.timestamp }.distinct()).hasSize(4)
        assertThat(f.requests).containsExactly(0x10, 0x22, 0x23, 0x23).inOrder()
        assertThat(checkpoints).containsExactly(118, 119).inOrder()
        assertThat(views.last()).isEqualTo(AiDexViewState(AiDexState.LIVE, start + 120 * MINUTE_MS, 3))
    }

    @Test fun expiredSessionsAndBadDeviceInfoStopWithoutGlucoseOrSetupWrites() = runTest {
        for (invalid in listOf(false, true)) {
            val reply = if (invalid) info.clone().apply { this[5] = 9 } else info
            val f = Fixtures(stamp, SensorEvent(CONTROL_PORT, reply), SensorEvent(DATA_PORT, live()))
            val s = AiDexSession(f, f, { start + 11 * 86_400_000L }, { 0L }, { _, _ -> error("insert") }, {}, { 0 }, { _, _ -> error("commit") })
            val problem = (runCatching { s.run() }.exceptionOrNull() as SensorUnavailable).problem
            assertThat(problem).isEqualTo(if (invalid) AiDexState.UNSUPPORTED else AiDexState.EXPIRED)
            assertThat(f.requests).containsExactly(0x10)
            assertThat(f.closes).isEqualTo(2)
        }
    }

    @Test fun missingStartNeverWritesOrRequestsAnActivation() = runTest {
        val f = Fixtures(ByteArray(9))
        val s = AiDexSession(f, f, { now }, { 0L }, { _, _ -> error("insert") }, {}, { 0 }, { _, _ -> error("commit") })
        val error = runCatching { s.run() }.exceptionOrNull() as SensorUnavailable
        assertThat(error.problem).isEqualTo(AiDexState.SESSION)
        assertThat(f.requests).isEmpty()
        assertThat(f.closes).isEqualTo(2)
    }
}
