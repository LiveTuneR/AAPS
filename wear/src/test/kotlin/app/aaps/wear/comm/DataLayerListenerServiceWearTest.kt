package app.aaps.wear.comm

import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.Event
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.wear.AAPSLoggerTest
import com.google.android.gms.wearable.MessageEvent
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
internal class DataLayerListenerServiceWearTest {

    private val rxBus: RxBus = mock()

    private fun service(): DataLayerListenerServiceWear =
        Robolectric.buildService(DataLayerListenerServiceWear::class.java).get().also {
            it.rxBus = rxBus
            it.aapsLogger = AAPSLoggerTest()
            it.sp = mock<SP>()
            it.aapsSchedulers = mock<AapsSchedulers>()
        }

    @Test
    fun `a command on the rx path is deserialized and republished tagged with the sender node`() {
        val sut = service()
        val rxPath = sut.getString(app.aaps.core.interfaces.R.string.path_rx_bridge)
        val command = EventData.ActionPing(1_000L)
        val message = mock<MessageEvent> {
            on { path } doReturn rxPath
            on { data } doReturn command.serialize().toByteArray()
            on { sourceNodeId } doReturn "node-1"
        }

        sut.onMessageReceived(message)

        val captor = argumentCaptor<Event>()
        verify(rxBus).send(captor.capture())
        val sent = captor.firstValue
        assertThat(sent).isInstanceOf(EventData.ActionPing::class.java)
        assertThat((sent as EventData).sourceNodeId).isEqualTo("node-1")
        assertThat(sut.activityLink.current).isEqualTo(WearActivityLink.Destination("node-1", false))
    }

    @Test
    fun `a message on an unknown path is ignored`() {
        val sut = service()
        val message = mock<MessageEvent> {
            on { path } doReturn "/some/other/path"
            on { data } doReturn ByteArray(0)
            on { sourceNodeId } doReturn "node-1"
        }

        sut.onMessageReceived(message)

        verify(rxBus, never()).send(any())
        assertThat(sut.activityLink.current).isNull()
    }

    @Test
    fun disconnectedPhoneIsNotAReusableActivityRoute() {
        val link = WearActivityLink()
        link.received("a", batch = true)
        link.discovered(link.current, "a")
        assertThat(link.current).isEqualTo(WearActivityLink.Destination("a", true))
        link.discovered(link.current, null)
        repeat(2_160) { assertThat(link.current).isNull() }
        link.discovered(link.current, "b")
        assertThat(link.current).isEqualTo(WearActivityLink.Destination("b", false))
        link.received("b", true)
        link.received("b")
        assertThat(link.current?.batch).isTrue()
        link.received("b", false)
        assertThat(link.current?.batch).isFalse()
    }

    @Test
    fun oldLookupCannotOverwriteNewerPacketEvenFromTheSamePhone() {
        val link = WearActivityLink()
        link.received("a", true)
        val before = link.current
        link.received("a")
        link.discovered(before, null)
        assertThat(link.current).isEqualTo(WearActivityLink.Destination("a", true))
        link.received("b")
        link.discovered(before, "a")
        assertThat(link.current).isEqualTo(WearActivityLink.Destination("b", false))
    }
}
