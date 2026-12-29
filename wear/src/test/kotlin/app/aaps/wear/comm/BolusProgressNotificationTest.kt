package app.aaps.wear.comm

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Looper
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.shared.impl.rx.bus.RxBusImpl
import app.aaps.wear.AAPSLoggerTest
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
internal class BolusProgressNotificationTest {

    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val clock get() = shadowOf(Looper.getMainLooper())
    private val card get() = shadowOf(manager).getNotification(DataLayerListenerServiceWear.BOLUS_PROGRESS_NOTIF_ID)
    private val sp = mock<SP>()
    private lateinit var handler: DataHandlerWear

    @Before fun init() {
        shadowOf(manager).setNotificationsEnabled(true)
        val logger = AAPSLoggerTest()
        handler = DataHandlerWear(context, RxBusImpl(logger), sp, mock(), logger, mock(), mock(), mock(), mock())
    }

    @Test fun previousCompletionCannotClearANewerCard() {
        handler.handleBolusProgress(EventData.BolusProgress(100, "done"))
        clock.idleFor(Duration.ofSeconds(4))
        assertThat(card).isNotNull()
        handler.handleBolusProgress(EventData.BolusProgress(10, "new"))
        clock.idleFor(Duration.ofSeconds(6))
        assertThat(card.extras.getString(Notification.EXTRA_TEXT)).isEqualTo("10% - new")
        assertThat(card.actions).hasLength(1)
        handler.handleBolusProgress(EventData.BolusProgress(100, "done"))
        clock.idleFor(Duration.ofSeconds(5))
        assertThat(card).isNull()
    }

    @Test fun abortedDeliveryClearsTheCardWithoutDisplaying100Percent() {
        handler.handleBolusProgress(EventData.BolusProgress(35, "in progress"))
        assertThat(card.actions).hasLength(1)
        handler.handleBolusProgress(EventData.BolusProgress(100, ""))
        assertThat(card).isNull()
        handler.handleBolusProgress(EventData.BolusProgress(5, "next"))
        clock.idleFor(Duration.ofSeconds(6))
        assertThat(card.extras.getString(Notification.EXTRA_TEXT)).isEqualTo("5% - next")
        assertThat(card.contentIntent).isNotNull()
    }

    @Test fun finishedCardDoesNotOfferToCancelAnEndedCommand() {
        handler.handleBolusProgress(EventData.BolusProgress(60, "in progress"))
        assertThat(card.contentIntent).isNotNull()
        handler.handleBolusProgress(EventData.BolusProgress(100, "done"))
        assertThat(card.extras.getString(Notification.EXTRA_TEXT)).isEqualTo("100% - done")
        assertThat(card.contentIntent).isNull()
        assertThat(card.actions.isNullOrEmpty()).isTrue()
        assertThat(card.extras.getString(Notification.EXTRA_SUB_TEXT)).isNull()
    }

    @Test fun aSecondCompletionGetsItsOwnFiveSeconds() {
        handler.handleBolusProgress(EventData.BolusProgress(100, "first"))
        clock.idleFor(Duration.ofSeconds(4))
        handler.handleBolusProgress(EventData.BolusProgress(100, "second"))
        clock.idleFor(Duration.ofSeconds(2))
        assertThat(card.extras.getString(Notification.EXTRA_TEXT)).isEqualTo("100% - second")
        clock.idleFor(Duration.ofSeconds(3))
        assertThat(card).isNull()
    }

    @Test fun revokedPermissionDoesNotLeaveAStaleCancelActionAndRecoveryDoesNotReplayIt() {
        handler.handleBolusProgress(EventData.BolusProgress(50, "active"))
        assertThat(card).isNotNull()
        shadowOf(manager).setNotificationsEnabled(false)
        handler.handleBolusProgress(EventData.BolusProgress(100, "complete"))
        assertThat(card).isNull()
        shadowOf(manager).setNotificationsEnabled(true)
        clock.idleFor(Duration.ofSeconds(6))
        assertThat(card).isNull()
        whenever(sp.getBoolean("vibrateOnBolus", true)).thenReturn(true)
        handler.handleBolusProgress(EventData.BolusProgress(5, "new"))
        assertThat(card.channelId).isEqualTo(DataLayerListenerServiceWear.AAPS_NOTIFY_CHANNEL_ID_BOLUS_PROGRESS)
        whenever(sp.getBoolean("vibrateOnBolus", true)).thenReturn(false)
        handler.handleBolusProgress(EventData.BolusProgress(10, "new"))
        assertThat(card.channelId).isEqualTo(DataLayerListenerServiceWear.AAPS_NOTIFY_CHANNEL_ID_BOLUS_PROGRESS_SILENT)
    }
}
