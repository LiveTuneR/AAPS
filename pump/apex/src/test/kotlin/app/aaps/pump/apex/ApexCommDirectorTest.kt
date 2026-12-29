package app.aaps.pump.apex

import app.aaps.pump.apex.connectivity.bluetooth.ApexTransport
import app.aaps.pump.apex.connectivity.bluetooth.ApexTransportWriteOutcome
import app.aaps.pump.apex.connectivity.bluetooth.Configuration
import app.aaps.pump.apex.connectivity.commands.device.Bolus
import app.aaps.pump.apex.connectivity.commands.device.CancelBolus
import app.aaps.pump.apex.connectivity.commands.device.DeviceCommand
import app.aaps.pump.apex.connectivity.commands.device.GetValue
import app.aaps.pump.apex.connectivity.commands.device.UpdateSystemState
import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import app.aaps.pump.apex.connectivity.commands.pump.PumpObjectModel
import app.aaps.pump.apex.connectivity.commands.pump.Version
import app.aaps.pump.apex.diagnostics.ApexTrace
import app.aaps.pump.apex.interfaces.ApexBluetoothCallback
import app.aaps.pump.apex.interfaces.ApexDeviceInfo
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class ApexCommDirectorTest : TestBase() {

    @Test
    fun `idle watchdog waits for a new connection without scheduling recurring checks`() = runTest {
        val (director, transport) = fixture()
        try {
            val next = async { director.awaitWatchdogWork() }
            runCurrent()
            advanceTimeBy(3_600_000L)
            assertThat(next.isCompleted).isFalse()
            assertThat(transport.connectGenerations).isEmpty()
            director.connect()
            runCurrent()
            assertThat(next.isCompleted).isTrue()
            transport.disconnected(1L)
            runCurrent()
            assertThat(async { director.awaitWatchdogWork() }.also { runCurrent() }.isCompleted).isTrue()
            director.disconnect()
            runCurrent()
            val idle = async { director.awaitWatchdogWork() }
            advanceTimeBy(60_000L)
            assertThat(idle.isCompleted).isFalse()
            idle.cancel()
        } finally { director.shutdown() }
    }

    @Test
    fun `routine connect requests cannot collapse the scheduled reconnect delay`() = runTest {
        val (director, transport) = fixture()
        try {
            director.connect()
            runCurrent()
            transport.disconnected(1L)
            runCurrent()
            repeat(20) { director.connect() }
            runCurrent()
            advanceTimeBy(999)
            runCurrent()
            assertThat(transport.connectGenerations).containsExactly(1L)
            advanceTimeBy(1)
            runCurrent()
            assertThat(transport.connectGenerations).containsExactly(1L, 2L).inOrder()
            transport.disconnected(2L)
            runCurrent()
            repeat(20) { director.connect() }
            runCurrent()
            advanceTimeBy(1999)
            runCurrent()
            assertThat(transport.connectGenerations).containsExactly(1L, 2L).inOrder()
            advanceTimeBy(1)
            runCurrent()
            assertThat(transport.connectGenerations).containsExactly(1L, 2L, 3L).inOrder()
            assertThat(transport.sent).isEmpty()
        } finally { director.shutdown() }
    }

    @Test
    fun `explicit stop and restart cancels the previous reconnect timer`() = runTest {
        val (director, transport) = fixture()
        try {
            director.connect()
            runCurrent()
            transport.disconnected(1L)
            runCurrent()
            director.disconnect()
            director.connect()
            runCurrent()
            advanceTimeBy(2000)
            runCurrent()
            assertThat(transport.connectGenerations).containsExactly(1L, 2L).inOrder()
            assertThat(transport.sent).isEmpty()
        } finally { director.shutdown() }
    }

    @Test
    fun `direct bolus without durable operation is blocked below plugin layer`() = runTest {
        val fixture = fixture(autoRespondToWrites = true)
        try {
            fixture.director.connect()
            runCurrent()
            fixture.transport.connected(1)
            runCurrent()
            assertThat(fixture.director.execute(Bolus(fixture.info, 40))).isNull()
            assertThat(fixture.transport.sent).isEmpty()
        } finally {
            fixture.director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `late transport callbacks cannot leave backoff or stopped state`() = runTest {
        val fixture = fixture()
        val director = fixture.director
        val transport = fixture.transport
        try {
            director.connect()
            runCurrent()
            assertThat(transport.connectGenerations).containsExactly(1L)

            transport.connected(1L)
            runCurrent()
            assertThat(director.linkState.value).isInstanceOf(ApexCommDirector.LinkState.Ready::class.java)

            transport.disconnected(1L)
            runCurrent()
            assertThat(director.linkState.value).isInstanceOf(ApexCommDirector.LinkState.Backoff::class.java)

            transport.connected(1L)
            runCurrent()
            assertThat(director.linkState.value).isInstanceOf(ApexCommDirector.LinkState.Backoff::class.java)

            director.stop()
            runCurrent()
            transport.connected(1L)
            runCurrent()
            assertThat(director.linkState.value).isEqualTo(ApexCommDirector.LinkState.Stopped)
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `cancel and bolus overtake queued reads when transport becomes ready`() = runTest {
        val fixture = fixture(autoRespondToWrites = true)
        val director = fixture.director
        val transport = fixture.transport
        try {
            director.connect()
            runCurrent()

            repeat(Configuration.COMM_BUFFERS_CAPACITY) {
                backgroundScope.launch { director.request(GetValue.Value.StatusV2) }
            }
            backgroundScope.launch { director.executeBolus(Bolus(fixture.info, 230), "test-operation") }
            backgroundScope.launch { director.execute(CancelBolus(fixture.info)) }
            runCurrent()
            assertThat(director.diagnosticSnapshot().queuedCommands)
                .isEqualTo(Configuration.COMM_BUFFERS_CAPACITY + 2)
            assertThat(director.queueDepth.value).isEqualTo(Configuration.COMM_BUFFERS_CAPACITY + 2)
            assertThat(director.pendingName.value).isNull()

            transport.connected(1L)
            runCurrent()
            advanceTimeBy(Configuration.COMMAND_GAP_MS * 2 + 1)
            runCurrent()

            assertThat(transport.sent.take(2).map { it::class.simpleName })
                .containsExactly("CancelBolus", "Bolus")
                .inOrder()
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `cancel preempts an in flight read`() = runTest {
        val fixture = fixture(autoRespondToWrites = true)
        val director = fixture.director
        val transport = fixture.transport
        try {
            director.connect()
            runCurrent()
            transport.connected(1L)
            runCurrent()

            val read = async { director.request(GetValue.Value.StatusV2) }
            runCurrent()
            advanceTimeBy(Configuration.READ_ONLY_COMMAND_GAP_MS + 1)
            runCurrent()
            assertThat(transport.sent.map { it::class.simpleName }).containsExactly("GetValue")
            assertThat(director.pendingName.value).isNotNull()
            assertThat(director.pendingName.value).isEqualTo(director.diagnosticSnapshot().pendingCommand)

            val cancel = async { director.execute(CancelBolus(fixture.info)) }
            runCurrent()
            assertThat(read.await()).isNull()

            advanceTimeBy(Configuration.COMMAND_GAP_MS + 1)
            runCurrent()
            assertThat(transport.sent.map { it::class.simpleName })
                .containsExactly("GetValue", "CancelBolus")
                .inOrder()
            assertThat(cancel.await()).isNotNull()
            assertThat(director.pendingName.value).isNull()
            assertThat(director.queueDepth.value).isEqualTo(0)
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `normal command waits after an unsolicited heartbeat`() = runTest {
        val fixture = fixture(autoRespondToWrites = true)
        val director = fixture.director
        val transport = fixture.transport
        try {
            director.connect()
            runCurrent()
            transport.connected(1L)
            runCurrent()
            transport.heartbeat(1L)
            runCurrent()

            val result = async { director.execute(UpdateSystemState(fixture.info, false)) }
            runCurrent()
            assertThat(transport.sent).isEmpty()

            advanceTimeBy(Configuration.HEARTBEAT_COMMAND_GAP_MS / 2)
            runCurrent()
            assertThat(transport.sent).isEmpty()

            advanceTimeBy(Configuration.HEARTBEAT_COMMAND_GAP_MS / 2 + 1)
            runCurrent()
            assertThat(transport.sent.map { it::class.simpleName }).containsExactly("UpdateSystemState")
            assertThat(result.await()).isNotNull()
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `a pending refill read yields to regular work and a late slot cannot satisfy the next request`() = runTest {
        val fixture = fixture()
        val director = fixture.director
        val transport = fixture.transport
        try {
            director.connect()
            runCurrent()
            transport.connected(1L)
            runCurrent()
            val journal = async { director.request(GetValue.Value.RefillHistory) }
            runCurrent()
            advanceTimeBy(Configuration.READ_ONLY_COMMAND_GAP_MS + 1)
            runCurrent()
            val normal = backgroundScope.async { director.request(GetValue.Value.StatusV1) }
            runCurrent()
            assertThat(journal.isCompleted).isTrue()
            assertThat(journal.await()).isNull()
            advanceTimeBy(Configuration.READ_ONLY_COMMAND_GAP_MS + 1)
            runCurrent()
            transport.refill(1L, 0)
            advanceTimeBy(Configuration.VALUE_COMPLETION_TIMEOUT + 1)
            runCurrent()
            assertThat(transport.sent.map { (it as GetValue).value })
                .containsExactly(GetValue.Value.RefillHistory, GetValue.Value.StatusV1).inOrder()
            assertThat(normal.isCompleted).isFalse()
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `a refill query uses a single read and only the active link supplies its rows`() = runTest {
        val fixture = fixture()
        val director = fixture.director
        val transport = fixture.transport
        try {
            director.connect()
            runCurrent()
            transport.connected(1L)
            runCurrent()
            val result = async { director.request(GetValue.Value.RefillHistory) }
            runCurrent()
            advanceTimeBy(Configuration.READ_ONLY_COMMAND_GAP_MS + 1)
            runCurrent()
            assertThat((transport.sent.single() as GetValue).value).isEqualTo(GetValue.Value.RefillHistory)
            transport.refill(0L, 0)
            transport.refill(1L, 1)
            transport.refill(1L, 0)
            runCurrent()
            advanceTimeBy(Configuration.VALUE_COMPLETION_TIMEOUT + 1)
            runCurrent()
            val rows = result.await()!!.filterIsInstance<app.aaps.pump.apex.refill.RefillFrame>()
            assertThat(rows.map { it.index }).containsExactly(1, 0).inOrder()
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `read command uses the wider read only gap`() = runTest {
        val fixture = fixture(autoRespondToWrites = true)
        val director = fixture.director
        val transport = fixture.transport
        try {
            director.connect()
            runCurrent()
            transport.connected(1L)
            runCurrent()

            val command = async { director.execute(UpdateSystemState(fixture.info, false)) }
            runCurrent()
            assertThat(command.await()).isNotNull()

            backgroundScope.launch { director.request(GetValue.Value.StatusV2) }
            runCurrent()
            advanceTimeBy(Configuration.COMMAND_GAP_MS + 1)
            runCurrent()
            assertThat(transport.sent.map { it::class.simpleName }).containsExactly("UpdateSystemState")

            advanceTimeBy(Configuration.READ_ONLY_COMMAND_GAP_MS - Configuration.COMMAND_GAP_MS)
            runCurrent()
            assertThat(transport.sent.map { it::class.simpleName })
                .containsExactly("UpdateSystemState", "GetValue")
                .inOrder()
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `screen observes one queue change per transition and no ticks during idle`() = runTest {
        val director = fixture().director
        val depths = mutableListOf<Int>()
        val names = mutableListOf<String?>()
        backgroundScope.launch { director.queueDepth.collect { depths += it } }
        backgroundScope.launch { director.pendingName.collect { names += it } }
        try {
            runCurrent()
            advanceTimeBy(60_000L)
            director.connect()
            runCurrent()
            val read = async { director.request(GetValue.Value.StatusV2) }
            runCurrent()
            assertThat(depths).containsExactly(0, 1).inOrder()
            advanceTimeBy(Configuration.REQUEST_ISSUE_TIMEOUT + 1)
            runCurrent()
            assertThat(read.await()).isNull()
            assertThat(depths).containsExactly(0, 1, 0).inOrder()
            assertThat(names).hasSize(1)
            assertThat(names.single()).isNull()
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `queued request expires without a transport and releases its slot`() = runTest {
        val fixture = fixture()
        val director = fixture.director
        try {
            director.connect()
            runCurrent()
            val result = async { director.execute(UpdateSystemState(fixture.info, false)) }
            runCurrent()

            advanceTimeBy(Configuration.REQUEST_ISSUE_TIMEOUT + 1)
            runCurrent()

            assertThat(result.await()).isNull()
            assertThat(director.diagnosticSnapshot().queuedCommands).isEqualTo(0)
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `disconnect completes an in flight command and late response is ignored`() = runTest {
        val fixture = fixture(autoRespondToWrites = false)
        val director = fixture.director
        val transport = fixture.transport
        try {
            director.connect()
            runCurrent()
            transport.connected(1L)
            runCurrent()

            val result = async { director.execute(UpdateSystemState(fixture.info, false)) }
            runCurrent()
            advanceTimeBy(Configuration.COMMAND_GAP_MS + 1)
            runCurrent()
            assertThat(transport.sent).hasSize(1)
            assertThat(director.pendingName.value).isNotNull()

            transport.disconnected(1L)
            runCurrent()
            assertThat(result.await()).isNull()
            assertThat(director.pendingName.value).isNull()
            assertThat(director.queueDepth.value).isEqualTo(0)
            assertThat(director.linkState.value).isInstanceOf(ApexCommDirector.LinkState.Backoff::class.java)

            transport.response(1L)
            runCurrent()
            assertThat(director.linkState.value).isInstanceOf(ApexCommDirector.LinkState.Backoff::class.java)
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `Ready is not exposed before asynchronous handshake reconciliation finishes`() = runTest {
        val reconciled = CompletableDeferred<Unit>()
        val fixture = fixture(handshake = { reconciled.await(); ApexCommDirector.HandshakeResult.READY })
        try {
            fixture.director.connect()
            runCurrent()
            fixture.transport.connected(1)
            runCurrent()
            assertThat(fixture.director.linkState.value).isInstanceOf(ApexCommDirector.LinkState.Handshaking::class.java)
            reconciled.complete(Unit)
            runCurrent()
            assertThat(fixture.director.linkState.value).isInstanceOf(ApexCommDirector.LinkState.Ready::class.java)
        } finally {
            fixture.director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `response from disconnected generation cannot complete current command`() = runTest {
        val fixture = fixture()
        try {
            fixture.director.connect()
            runCurrent()
            fixture.transport.connected(1)
            runCurrent()
            fixture.transport.disconnected(1)
            runCurrent()
            advanceTimeBy(120_000)
            runCurrent()
            val generation = fixture.transport.connectGenerations.last()
            assertThat(generation).isGreaterThan(1)
            fixture.transport.connected(generation)
            runCurrent()
            val command = async { fixture.director.execute(UpdateSystemState(fixture.info, false)) }
            runCurrent()
            advanceTimeBy(Configuration.COMMAND_GAP_MS + 1)
            runCurrent()
            fixture.transport.response(1)
            runCurrent()
            assertThat(command.isCompleted).isFalse()
            fixture.transport.response(generation)
            runCurrent()
            assertThat(command.await()).isNotNull()
        } finally {
            fixture.director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `shadow cannot be requested through regular history and opt out during the gap prevents the read`() = runTest {
        val (director, transport) = fixture()
        try {
            assertThat(director.shadowDays { true }).isNull()
            director.connect()
            runCurrent()
            transport.connected(1L)
            runCurrent()
            assertThat(director.request(GetValue.Value.ShadowDays)).isNull()
            var enabled = true
            val attempt = async { director.shadowDays { enabled } }
            runCurrent()
            enabled = false
            advanceTimeBy(Configuration.READ_ONLY_COMMAND_GAP_MS + 1)
            runCurrent()
            assertThat(attempt.await()).isNull()
            assertThat(transport.sent).isEmpty()
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `shadow accepts only current generation and never dispatches orphan statistics to service`() = runTest {
        val forwarded = mutableListOf<PumpObjectModel>()
        val (director, transport) = fixture(onData = { forwarded.add(it) })
        try {
            director.connect()
            runCurrent()
            transport.connected(1L)
            runCurrent()
            val attempt = async { director.shadowDays { true } }
            runCurrent()
            advanceTimeBy(Configuration.READ_ONLY_COMMAND_GAP_MS + 1)
            runCurrent()
            transport.day(0L)
            transport.day(1L)
            runCurrent()
            advanceTimeBy(Configuration.VALUE_COMPLETION_TIMEOUT + 1)
            runCurrent()
            val frame = attempt.await()!!.single()
            assertThat(frame).isInstanceOf(app.aaps.pump.apex.shadow.ShadowFrame::class.java)
            transport.day(1L)
            runCurrent()
            assertThat(forwarded).isEmpty()
            assertThat((transport.sent.single() as GetValue).value).isEqualTo(GetValue.Value.ShadowDays)
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `ordinary status preempts shadow and late counters cannot complete it`() = runTest {
        val forwarded = mutableListOf<PumpObjectModel>()
        val (director, transport) = fixture(onData = { forwarded.add(it) })
        try {
            director.connect()
            runCurrent()
            transport.connected(1L)
            runCurrent()
            val attempt = async { director.shadowDays { true } }
            runCurrent()
            advanceTimeBy(Configuration.READ_ONLY_COMMAND_GAP_MS + 1)
            runCurrent()
            val normal = backgroundScope.async { director.request(GetValue.Value.StatusV1) }
            runCurrent()
            assertThat(attempt.isCompleted).isTrue()
            assertThat(attempt.await()).isNull()
            advanceTimeBy(Configuration.READ_ONLY_COMMAND_GAP_MS + 1)
            runCurrent()
            transport.day(1L)
            runCurrent()
            assertThat(normal.isCompleted).isFalse()
            assertThat(forwarded).isEmpty()
            assertThat(transport.sent.map { (it as GetValue).value }).containsExactly(
                GetValue.Value.ShadowDays, GetValue.Value.StatusV1
            ).inOrder()
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `cancel during shadow gap keeps its own deadline without issuing the observer command`() = runTest {
        val (director, transport, info) = fixture(autoRespondToWrites = true)
        try {
            director.connect()
            runCurrent()
            transport.connected(1L)
            runCurrent()
            val shadow = async { director.shadowDays { true } }
            runCurrent()
            val cancel = async { director.execute(CancelBolus(info)) }
            runCurrent()
            assertThat(shadow.isCompleted).isTrue()
            assertThat(shadow.await()).isNull()
            advanceTimeBy(Configuration.COMMAND_GAP_MS + 1)
            runCurrent()
            assertThat(transport.sent.single()).isInstanceOf(CancelBolus::class.java)
            assertThat(cancel.await()).isNotNull()
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    @Test
    fun `shadow silence does not disconnect retry or preempt a refill`() = runTest {
        val (director, transport) = fixture()
        try {
            director.connect()
            runCurrent()
            transport.connected(1L)
            runCurrent()
            val attempt = async { director.shadowDays { true } }
            runCurrent()
            advanceTimeBy(Configuration.READ_ONLY_COMMAND_GAP_MS + 4_100L)
            runCurrent()
            assertThat(attempt.await()).isNull()
            assertThat(director.linkState.value).isInstanceOf(ApexCommDirector.LinkState.Ready::class.java)
            val journal = async { director.request(GetValue.Value.RefillHistory) }
            runCurrent()
            advanceTimeBy(Configuration.READ_ONLY_COMMAND_GAP_MS + 1)
            runCurrent()
            assertThat(director.shadowDays { true }).isNull()
            assertThat(journal.isCompleted).isFalse()
            transport.refill(1L, 0)
            transport.refill(1L, 1)
            runCurrent()
            advanceTimeBy(Configuration.VALUE_COMPLETION_TIMEOUT + 1)
            runCurrent()
            assertThat(journal.await()).hasSize(2)
            assertThat(transport.sent).hasSize(2)
        } finally {
            director.shutdown()
            runCurrent()
        }
    }

    private fun kotlinx.coroutines.test.TestScope.fixture(
        autoRespondToWrites: Boolean = false,
        onData: (PumpObjectModel) -> Unit = {},
        handshake: suspend () -> ApexCommDirector.HandshakeResult = { ApexCommDirector.HandshakeResult.READY }
    ): Fixture {
        val transport = FakeTransport(autoRespondToWrites)
        val info = FakeDeviceInfo()
        val director = ApexCommDirector(transport, aapsLogger, info, mock<ApexTrace>())
        director.setCallback(object : ApexCommDirector.Callback {
            override suspend fun onHandshake() = handshake()
            override fun onDisconnected(reason: String) = Unit
            override suspend fun onPumpData(value: PumpObjectModel) = onData(value)
        })
        director.start(StandardTestDispatcher(testScheduler))
        runCurrent()
        return Fixture(director, transport, info)
    }

    private data class Fixture(
        val director: ApexCommDirector,
        val transport: FakeTransport,
        val info: FakeDeviceInfo,
    )

    private class FakeTransport(
        private val autoRespondToWrites: Boolean,
    ) : ApexTransport {
        private var callback: ApexBluetoothCallback? = null
        private var generation = 0L
        val connectGenerations = CopyOnWriteArrayList<Long>()
        val sent = CopyOnWriteArrayList<DeviceCommand>()

        override fun setCallback(callback: ApexBluetoothCallback?) {
            this.callback = callback
        }

        override fun connect(generation: Long) {
            this.generation = generation
            connectGenerations += generation
        }

        override fun disconnect() = Unit
        override fun shutdown() = Unit

        override suspend fun send(command: DeviceCommand, onFirstWriteIssued: (() -> Unit)?): ApexTransportWriteOutcome {
            onFirstWriteIssued?.invoke()
            sent += command
            if (autoRespondToWrites && command !is GetValue) response(generation)
            return ApexTransportWriteOutcome.ISSUED_CONFIRMED_BY_GATT
        }

        fun connected(generation: Long) = callback?.onConnect(generation)
        fun day(generation: Long) = callback?.onPumpCommand(generation, app.aaps.pump.apex.shadow.shadowWire())
        fun disconnected(generation: Long) = callback?.onDisconnect(generation)
        fun refill(generation: Long, index: Int) = callback?.onPumpCommand(
            generation, app.aaps.pump.apex.refill.refillWire(index, 2, index))
        fun response(generation: Long) = callback?.onPumpCommand(generation, acceptedResponse())
        fun heartbeat(generation: Long) = callback?.onPumpCommand(
            generation,
            PumpCommand(ubyteArrayOf(0xaau, 0x06u, 0x00u, 0xa5u, 0x01u, 0x00u, 0x81u, 0xa2u).toByteArray()),
        )

        private fun acceptedResponse(): PumpCommand {
            val data = ubyteArrayOf(0xaau, 0x0au, 0x00u, 0xa1u, 0x55u, 0xaau, 0x00u, 0x00u, 0x00u, 0x00u).toByteArray()
            val checksum = PumpCommand(data).calculatedChecksum()
            data[data.lastIndex - 1] = checksum[0]
            data[data.lastIndex] = checksum[1]
            return PumpCommand(data)
        }
    }

    private class FakeDeviceInfo : ApexDeviceInfo {
        override var serialNumber = "12345678"
        override val version: Version? = null
    }
}
