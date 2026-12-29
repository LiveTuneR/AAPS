package app.aaps.pump.medtrum.services

import app.aaps.pump.medtrum.ble.MedtrumBleTransport
import app.aaps.pump.medtrum.code.ConnectionState
import app.aaps.pump.medtrum.comm.packets.ActivatePacket
import app.aaps.pump.medtrum.comm.packets.GetRecordPacket
import app.aaps.pump.medtrum.comm.packets.MedtrumPacket
import app.aaps.pump.medtrum.comm.packets.PrimePacket
import app.aaps.pump.medtrum.comm.packets.SetBolusPacket
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** No pump traffic. Synchronous and delayed callbacks from a fake radio exercise the actual service.
 * Test-only reflection keeps the application free of a shortcut to its connected state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MedtrumExchangeTest {
    private val radio = mock<MedtrumBleTransport>()
    private val service = MedtrumService()
    private val send = MedtrumService::class.java.getDeclaredMethod(
        "sendPacketAndGetResponse", MedtrumPacket::class.java, Long::class.javaPrimitiveType
    ).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun ready() {
        val states = MedtrumService::class.java.getDeclaredField("states").apply { isAccessible = true }
            .get(service) as AtomicReference<Any>
        val readyType = MedtrumService::class.java.declaredClasses.single { it.simpleName == "ReadyState" }
        states.set(readyType.getDeclaredConstructor(MedtrumService::class.java).apply { isAccessible = true }.newInstance(service))
    }

    @Before fun init() {
        service.aapsLogger = mock()
        service.medtrumPump = mock()
        service.bleTransport = radio
        whenever(service.medtrumPump.connectionState).thenReturn(ConnectionState.CONNECTED)
        ready()
    }

    @After fun finish() = service.onDestroy()

    private fun runCommand(packet: MedtrumPacket, timeout: Long = 0): Boolean {
        whenever(packet.getRequest()).thenReturn(byteArrayOf(1))
        return send.invoke(service, packet, timeout) as Boolean
    }

    @Test fun anImmediateReplyBelongsToTheSubmittingOperationAndAStaleFailureCannotSendItAgain() {
        val packet = mock<SetBolusPacket>()
        whenever(packet.handleResponse(any())).thenReturn(true)
        doAnswer { service.onIndication(byteArrayOf(0)); Unit }.whenever(radio).sendMessage(any())
        assertTrue(runCommand(packet))
        service.onSendMessageError("late callback", true)
        verify(radio, times(1)).sendMessage(any())
        verify(radio, never()).disconnect(any<String>())
    }

    @Test fun anAmbiguousWriteNeverRepeatsBolusPrimeOrActivation() {
        doAnswer { service.onSendMessageError("GATT 129", true); Unit }.whenever(radio).sendMessage(any())
        for (packet in listOf(mock<SetBolusPacket>(), mock<PrimePacket>(), mock<ActivatePacket>())) {
            ready()
            assertFalse(runCommand(packet))
            service.onSendMessageError("late callback", true)
            verify(packet, times(1)).getRequest()
        }
        verify(radio, times(3)).sendMessage(any())
        verify(radio, times(3)).disconnect("onSendMessageError")
    }

    @Test fun theExistingRetryForAReadStillWorksAndStopsAfterConfirmation() {
        val packet = mock<GetRecordPacket>()
        whenever(packet.handleResponse(any())).thenReturn(true)
        var attempt = 0
        doAnswer {
            if (++attempt == 1) service.onSendMessageError("read failed", true)
            else service.onIndication(byteArrayOf(0))
            Unit
        }.whenever(radio).sendMessage(any())
        assertTrue(runCommand(packet))
        service.onSendMessageError("old failure", true)
        verify(radio, times(2)).sendMessage(any())
        verify(radio, never()).disconnect(any<String>())
    }

    @Test fun aTimeoutAndLateReplyCannotCompleteANewCommand() {
        val packet = mock<SetBolusPacket>()
        assertFalse(runCommand(packet))
        service.onIndication(byteArrayOf(0))
        service.onSendMessageError("late failure", true)
        verify(radio).disconnect("Timeout")
        verify(radio, times(1)).sendMessage(any())
        verify(packet, never()).handleResponse(any())
        assertFalse(runCommand(mock<GetRecordPacket>()))
    }

    @Test fun theReadRetryBudgetIsFiniteAndDoesNotTransferToANewRequest() {
        val packet = mock<GetRecordPacket>()
        doAnswer { service.onSendMessageError("read failed", true); Unit }.whenever(radio).sendMessage(any())
        assertFalse(runCommand(packet))
        repeat(5) { service.onSendMessageError("retired link", true) }
        verify(radio, times(4)).sendMessage(any())
        verify(radio).disconnect("onSendMessageError")
        verify(radio, never()).disconnect("Timeout")
    }

    @Test fun anExplicitlyRejectedResponseCannotBecomeASuccessOrAuthorizeAReplay() {
        val packet = mock<SetBolusPacket>()
        whenever(packet.handleResponse(any())).thenReturn(false)
        whenever(packet.failed).thenReturn(true)
        doAnswer { service.onIndication(byteArrayOf(0)); Unit }.whenever(radio).sendMessage(any())
        assertFalse(runCommand(packet))
        service.onSendMessageError("late", true)
        verify(radio).sendMessage(any())
        verify(radio, never()).disconnect(any<String>())
    }

    @Test fun serviceShutdownWakesAPendingReadWithoutWaitingForTheCommandTimeout() {
        val submitted = CountDownLatch(1)
        val answer = AtomicReference<Boolean>()
        val packet = mock<GetRecordPacket>()
        doAnswer { submitted.countDown(); Unit }.whenever(radio).sendMessage(any())
        val waiter = Thread { answer.set(runCommand(packet, 15)) }
        try {
            waiter.start()
            assertTrue(submitted.await(5, TimeUnit.SECONDS))
            service.onDestroy()
            waiter.join(5000L)
            assertFalse(waiter.isAlive)
            assertEquals(false, answer.get())
            verify(radio).sendMessage(any())
            verify(radio, never()).disconnect("Timeout")
        } finally {
            if (waiter.isAlive) {
                waiter.interrupt()
                waiter.join(5000L)
            }
        }
    }

    @Test fun aDisconnectCompletesTheActualWaitAndAConcurrentRequestCannotReplaceIt() {
        val entered = CountDownLatch(1)
        val answered = AtomicReference<Boolean>()
        val first = mock<GetRecordPacket>()
        doAnswer { entered.countDown(); Unit }.whenever(radio).sendMessage(any())
        val waiter = Thread { answered.set(runCommand(first, 15)) }
        try {
            waiter.start()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertFalse(runCommand(mock<SetBolusPacket>()))
            service.onDisconnected()
            waiter.join(5000L)
            assertFalse(waiter.isAlive)
            assertEquals(false, answered.get())
            verify(radio, times(1)).sendMessage(any())
            verify(radio, never()).disconnect(any<String>())
        } finally {
            if (waiter.isAlive) {
                waiter.interrupt()
                waiter.join(5000L)
            }
        }
    }
}
