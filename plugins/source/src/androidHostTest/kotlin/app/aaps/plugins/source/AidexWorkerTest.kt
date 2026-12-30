package app.aaps.plugins.source

import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.receivers.Intents
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventRefreshOverview
import app.aaps.core.keys.interfaces.LongNonPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.times
import org.mockito.kotlin.whenever

class AidexWorkerTest : TestBaseWithProfile() {

    @Mock lateinit var workerParameters: WorkerParameters
    @Mock lateinit var persistenceLayer: PersistenceLayer

    private val rxBusMock: RxBus = mock()
    private lateinit var aidexPlugin: AidexPlugin
    private lateinit var worker: AidexPlugin.AidexWorker

    private fun inputDataOf(
        timestamp: Long = 1_700_000_000_000L,
        bgType: String? = "mg/dl",
        bgValue: Double = 120.0,
        bgSlopeName: String? = "Flat",
        sensorExpired: Boolean = false,
        sensorError: Boolean = false,
        sensorStabilizing: Boolean = false,
        replaceSensor: Boolean = false,
        signalLost: Boolean = false,
    ) = workDataOf(
        Intents.AIDEX_TIMESTAMP to timestamp,
        Intents.AIDEX_BG_TYPE to bgType,
        Intents.AIDEX_BG_VALUE to bgValue,
        Intents.AIDEX_BG_SLOPE_NAME to bgSlopeName,
        Intents.AIDEX_SENSOR_EXPIRED to sensorExpired,
        Intents.EXTRA_SENSOR_ERROR to sensorError,
        Intents.EXTRA_SENSOR_STABILIZING to sensorStabilizing,
        Intents.EXTRA_REPLACE_SENSOR to replaceSensor,
        Intents.EXTRA_SIGNAL_LOST to signalLost,
    )

    @BeforeEach
    fun setup() {
        createPlugin(mock())
    }

    private fun createPlugin(local: Preferences) {
        // Real plugin instance — the worker writes & reads `_hasSensorError` on it; a mock
        // wouldn't preserve that state.
        aidexPlugin = AidexPlugin(
            rh = mock<ResourceHelper>(),
            aapsLogger = aapsLogger,
            preferences = local,
            config = mock<Config>(),
            notificationManager = notificationManager,
        )
        whenever(workerParameters.inputData).thenReturn(inputDataOf())
        worker = AidexPlugin.AidexWorker(context, workerParameters, aapsLogger, fabricPrivacy, aidexPlugin, persistenceLayer, rxBusMock)
    }

    private fun reMockInput(data: androidx.work.Data) {
        whenever(workerParameters.inputData).thenReturn(data)
        worker = AidexPlugin.AidexWorker(context, workerParameters, aapsLogger, fabricPrivacy, aidexPlugin, persistenceLayer, rxBusMock)
    }

    @Test
    fun `plugin disabled returns success no-op`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, false)

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success(workDataOf("Result" to "Plugin not enabled")))
        verify(persistenceLayer, never()).insertCgmSourceData(any(), any(), any(), anyOrNull())
        verify(rxBusMock, never()).send(any())
    }

    @Test
    fun historyCannotPublishWithoutTheLiveHeadEvenIfItArrivesFirst(@org.junit.jupiter.api.io.TempDir folder: java.io.File) = runTest {
        val head = System.currentTimeMillis() - 3_000
        whenever(context.noBackupFilesDir).thenReturn(folder)
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        val rows = mutableListOf<List<GV>>()
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).thenAnswer {
            val input = it.getArgument<List<GV>>(1)
            rows.add(input)
            PersistenceLayer.TransactionResult<GV>().apply {
                inserted.addAll(input)
                historyHandled = input.drop(1).map { point -> point.timestamp }
            }
        }
        suspend fun deliver(time: Long, slope: String, kind: String?, current: Long = head) {
            val data = androidx.work.Data.Builder().putAll(inputDataOf(timestamp = time, bgSlopeName = slope))
                .putBoolean(AidexPlugin.LUMI_CHANNEL, true)
            if (kind != null) data.putString(AidexPlugin.LUMI_KIND, kind).putLong(AidexPlugin.LUMI_HEAD, current)
            reMockInput(data.build())
            worker.doWork()
        }
        deliver(head - 60_000, "NONE", "history")
        deliver(head - 120_000, "NONE", null)
        deliver(head - 60_000, "NONE", "history")
        deliver(head - 180_000, "Flat", "history")
        deliver(head - 240_000, "NONE", "live", head - 240_000)
        deliver(head - 300_000, "Flat", "invalid")
        assertThat(rows).isEmpty()
        verify(rxBusMock, never()).send(any<EventRefreshOverview>())
        createPlugin(mock())
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        deliver(head, "Flat", "live")
        assertThat(rows.single().map { it.timestamp }).containsExactly(head, head - 120_000, head - 60_000).inOrder()
        assertThat(LumiHistoryBuffer(folder).before(head, head + 1)).isEmpty()
        verify(rxBusMock, times(1)).send(any<EventRefreshOverview>())
    }

    @Test
    fun `valid mg per dl reading inserts data and refreshes overview`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        whenever(persistenceLayer.insertCgmSourceData(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()))
            .thenReturn(PersistenceLayer.TransactionResult())

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        val expectedGv = GV(
            timestamp = 1_700_000_000_000L,
            value = 120.0,
            raw = null,
            noise = null,
            trendArrow = TrendArrow.FLAT,
            sourceSensor = SourceSensor.AIDEX
        )
        verify(persistenceLayer).insertCgmSourceData(Sources.Aidex, listOf(expectedGv), emptyList(), null)
        verify(rxBusMock).send(any<EventRefreshOverview>())
    }

    @Test
    fun `mmol per l reading is converted to mg per dl before insert`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        whenever(persistenceLayer.insertCgmSourceData(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()))
            .thenReturn(PersistenceLayer.TransactionResult())
        reMockInput(inputDataOf(bgType = "mmol/l", bgValue = 6.0))

        worker.doWork()

        val expectedGv = GV(
            timestamp = 1_700_000_000_000L,
            value = 6.0 * Constants.MMOLL_TO_MGDL,
            raw = null,
            noise = null,
            trendArrow = TrendArrow.FLAT,
            sourceSensor = SourceSensor.AIDEX
        )
        verify(persistenceLayer).insertCgmSourceData(Sources.Aidex, listOf(expectedGv), emptyList(), null)
    }

    @Test
    fun `sensor error blocks insert`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        reMockInput(inputDataOf(sensorError = true))

        worker.doWork()

        assertThat(aidexPlugin.hasSensorError()).isTrue()
        verify(persistenceLayer, never()).insertCgmSourceData(any(), any(), any(), anyOrNull())
        verify(rxBusMock, never()).send(any())
    }

    @Test
    fun `sensor expired blocks insert and flips hasSensorError`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        reMockInput(inputDataOf(sensorExpired = true))

        worker.doWork()

        assertThat(aidexPlugin.hasSensorError()).isTrue()
        verify(persistenceLayer, never()).insertCgmSourceData(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `zero bg value blocks insert`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        reMockInput(inputDataOf(bgValue = 0.0))

        worker.doWork()

        verify(persistenceLayer, never()).insertCgmSourceData(any(), any(), any(), anyOrNull())
        verify(rxBusMock, never()).send(any())
    }

    @Test
    fun `hasSensorError clears after a clean reading following a faulted one`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        whenever(persistenceLayer.insertCgmSourceData(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()))
            .thenReturn(PersistenceLayer.TransactionResult())

        // First: faulted reading sets the flag and blocks insert
        reMockInput(inputDataOf(sensorError = true))
        worker.doWork()
        assertThat(aidexPlugin.hasSensorError()).isTrue()

        // Then: clean reading clears the flag and inserts
        reMockInput(inputDataOf())
        worker.doWork()
        assertThat(aidexPlugin.hasSensorError()).isFalse()
        verify(persistenceLayer).insertCgmSourceData(eq(Sources.Aidex), any(), any(), anyOrNull())
    }

    @Test
    fun `persistence exception surfaces as Result failure`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        whenever(persistenceLayer.insertCgmSourceData(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()))
            .thenThrow(RuntimeException("boom"))

        val result = worker.doWork()

        assertThat(result).isInstanceOf(ListenableWorker.Result.Failure::class.java)
    }

    @Test
    fun `Lumi gap fill persists at the original time without clearing a newer signal loss`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).thenReturn(PersistenceLayer.TransactionResult())
        val t = 1_700_000_000_000L
        reMockInput(inputDataOf(timestamp = t, signalLost = true))
        worker.doWork()
        val older = t - 400 * 60_000
        reMockInput(inputDataOf(timestamp = older, bgType = " mg/dL ", bgSlopeName = "NONE"))
        worker.doWork()
        val recovered = GV(timestamp = older, value = 120.0, raw = null, noise = null, trendArrow = TrendArrow.NONE,
            sourceSensor = SourceSensor.AIDEX)
        verify(persistenceLayer).insertCgmSourceData(Sources.Aidex, listOf(recovered), emptyList(), null)
        assertThat(aidexPlugin.hasSensorError()).isTrue()
        verify(notificationManager, never()).dismiss(NotificationId.AIDEX_SIGNAL_LOST)
        reMockInput(inputDataOf(timestamp = t + 60_000))
        worker.doWork()
        assertThat(aidexPlugin.hasSensorError()).isFalse()
        verify(notificationManager).dismiss(NotificationId.AIDEX_SIGNAL_LOST)
    }

    @Test
    fun `late faults cannot dismiss a newer error and an invalid reading cannot clear either`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        reMockInput(inputDataOf(sensorError = true))
        worker.doWork()
        reMockInput(inputDataOf(timestamp = 1_699_999_940_000L, signalLost = true))
        worker.doWork()
        reMockInput(inputDataOf(bgValue = 0.0))
        worker.doWork()
        assertThat(aidexPlugin.hasSensorError()).isTrue()
        verify(notificationManager, never()).dismiss(NotificationId.AIDEX_SENSOR_ERROR)
        verify(persistenceLayer, never()).insertCgmSourceData(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `a newer failed write is not evidence that the sensor recovered`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        reMockInput(inputDataOf(sensorExpired = true))
        worker.doWork()
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).thenThrow(IllegalStateException("fixture"))
        reMockInput(inputDataOf(timestamp = 1_700_000_060_000L))
        assertThat(worker.doWork()).isInstanceOf(ListenableWorker.Result.Failure::class.java)
        assertThat(aidexPlugin.hasSensorError()).isTrue()
        verify(notificationManager, never()).dismiss(NotificationId.AIDEX_SENSOR_EXPIRED)
    }

    @Test
    fun `unknown units invalid time and nonfinite numbers never reach glucose storage`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        for (invalid in listOf(inputDataOf(timestamp = 0L), inputDataOf(timestamp = 1_700_000_000L),
            inputDataOf(timestamp = Long.MAX_VALUE), inputDataOf(bgType = "unknown"), inputDataOf(bgType = null),
            inputDataOf(bgValue = Double.POSITIVE_INFINITY), inputDataOf(bgValue = Double.NaN))) {
            reMockInput(invalid)
            worker.doWork()
        }
        verify(persistenceLayer, never()).insertCgmSourceData(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
        verify(rxBusMock, never()).send(any<EventRefreshOverview>())
    }

    @Test
    fun `status without a sample still reports a fault and cannot poison the time watermark`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        reMockInput(inputDataOf(timestamp = Long.MAX_VALUE, bgValue = 0.0, sensorError = true))
        worker.doWork()
        assertThat(aidexPlugin.hasSensorError()).isTrue()
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).thenReturn(PersistenceLayer.TransactionResult())
        reMockInput(inputDataOf(timestamp = System.currentTimeMillis(), bgType = "mmol/L", bgValue = 6.0))
        worker.doWork()
        assertThat(aidexPlugin.hasSensorError()).isFalse()
    }

    @Test
    fun `after plugin recreation Lumi history cannot clear a newer warning before recovery`() = runTest {
        val local = mock<Preferences>()
        val saved = mutableMapOf<LongNonPreferenceKey, Long>()
        whenever(local.get(any<LongNonPreferenceKey>())).thenAnswer { saved[it.getArgument(0)] ?: 0L }
        doAnswer {
            saved[it.getArgument(0)] = it.getArgument(1)
            Unit
        }.whenever(local).put(any<LongNonPreferenceKey>(), any<Long>())
        fun restart() {
            createPlugin(local)
            aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        }
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).thenReturn(PersistenceLayer.TransactionResult())
        val t = 1_700_000_000_000L
        restart()
        reMockInput(inputDataOf(timestamp = t, signalLost = true))
        worker.doWork()
        restart()
        reMockInput(inputDataOf(timestamp = t - 400 * 60_000, bgSlopeName = "NONE"))
        worker.doWork()
        verify(persistenceLayer).insertCgmSourceData(eq(Sources.Aidex), any(), any(), anyOrNull())
        verify(notificationManager, never()).dismiss(NotificationId.AIDEX_SIGNAL_LOST)
        assertThat(aidexPlugin.hasSensorError()).isTrue()
        reMockInput(inputDataOf(timestamp = t - 60_000, sensorError = true))
        worker.doWork()
        verify(notificationManager, never()).dismiss(NotificationId.AIDEX_SIGNAL_LOST)
        reMockInput(inputDataOf(timestamp = t + 60_000))
        worker.doWork()
        verify(notificationManager).dismiss(NotificationId.AIDEX_SIGNAL_LOST)
        restart()
        assertThat(aidexPlugin.hasSensorError()).isFalse()
        assertThat(saved.keys.single().exportable).isFalse()
        assertThat(saved.keys.single().sync).isNull()
        verify(local, times(2)).put(any<LongNonPreferenceKey>(), any<Long>())
    }

    @Test
    fun `a replacement sensor warming up keeps its warning through an older gap fill`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).thenReturn(PersistenceLayer.TransactionResult())
        val t = 1_700_000_000_000L
        reMockInput(inputDataOf(timestamp = t, replaceSensor = true))
        worker.doWork()
        reMockInput(inputDataOf(timestamp = t + 120_000, sensorStabilizing = true))
        worker.doWork()
        reMockInput(inputDataOf(timestamp = t - 60_000))
        worker.doWork()
        verify(notificationManager).dismiss(NotificationId.AIDEX_SENSOR_STABILIZING) // only the initial replacement
        assertThat(aidexPlugin.hasSensorError()).isTrue()
        reMockInput(inputDataOf(timestamp = t + 180_000))
        worker.doWork()
        verify(notificationManager, times(2)).dismiss(NotificationId.AIDEX_SENSOR_STABILIZING)
        assertThat(aidexPlugin.hasSensorError()).isFalse()
    }

    @Test
    fun `duplicate Lumi broadcasts still reach persistence but do not invalidate the UI or relock notifications`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        whenever(persistenceLayer.insertCgmSourceData(any(),any(),any(),anyOrNull())).thenReturn(PersistenceLayer.TransactionResult())
        repeat(12) {
            reMockInput(inputDataOf())
            worker.doWork()
        }
        verify(persistenceLayer, times(12)).insertCgmSourceData(any(),any(),any(),anyOrNull())
        verify(aidexPlugin.preferences, never()).put(any<LongNonPreferenceKey>(), any<Long>())
        verify(rxBusMock, times(1)).send(any<EventRefreshOverview>())
        verify(notificationManager, times(1)).dismiss(NotificationId.AIDEX_SIGNAL_LOST)
        reMockInput(inputDataOf(bgValue = 121.0))
        worker.doWork()
        reMockInput(inputDataOf(bgValue = 121.0, bgSlopeName = "NONE"))
        worker.doWork()
        verify(rxBusMock, times(3)).send(any<EventRefreshOverview>())
    }

    @Test
    fun `signal recovery and database changes always refresh even if the display value is identical`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        val changed = PersistenceLayer.TransactionResult<GV>().apply { updated.add(mock()) }
        whenever(persistenceLayer.insertCgmSourceData(any(),any(),any(),anyOrNull())).thenReturn(
            PersistenceLayer.TransactionResult(), changed, PersistenceLayer.TransactionResult())
        for (lost in listOf(false, false, true, false)) {
            reMockInput(inputDataOf(signalLost = lost))
            worker.doWork()
        }
        verify(rxBusMock, times(3)).send(any<EventRefreshOverview>())
        verify(notificationManager, times(2)).dismiss(NotificationId.AIDEX_SIGNAL_LOST)
        assertThat(aidexPlugin.hasSensorError()).isFalse()
    }

    @Test
    fun `Lumi unchanged history does not displace live display and inserted history still redraws`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        val same = PersistenceLayer.TransactionResult<GV>()
        val changed = PersistenceLayer.TransactionResult<GV>().apply { inserted.add(mock()) }
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).thenReturn(
            same, changed, same, same, same, same
        )
        val latest = 1_700_000_000_000L
        for (age in listOf(0, 407, 406, 405, 407, 0)) {
            reMockInput(inputDataOf(timestamp = latest - 60_000L * age, bgSlopeName = if (age == 0) "Flat" else "NONE"))
            assertThat(worker.doWork()).isEqualTo(ListenableWorker.Result.success())
        }
        verify(persistenceLayer, times(6)).insertCgmSourceData(any(), any(), any(), anyOrNull())
        verify(rxBusMock, times(2)).send(any<EventRefreshOverview>())
    }

    @Test
    fun `a failed warning is retried and other flags still alert without accepting the bad point`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        val expired = NotificationId.AIDEX_SENSOR_EXPIRED
        val error = NotificationId.AIDEX_SENSOR_ERROR
        var fail = true
        val posted = mutableListOf<NotificationId>()
        doAnswer {
            val id = it.getArgument<NotificationId>(0)
            posted.add(id)
            if (id == expired && fail) {
                fail = false
                throw IllegalStateException("temporary notification error")
            }
            null
        }.whenever(notificationManager).post(any<NotificationId>(), any<TextRef>(), any<NotificationLevel>(),
            any(), any(), any(), anyOrNull(), any(), anyOrNull())
        repeat(3) {
            reMockInput(inputDataOf(sensorExpired = true, sensorError = true))
            assertThat(worker.doWork()).isEqualTo(ListenableWorker.Result.success())
            assertThat(aidexPlugin.hasSensorError()).isTrue()
        }
        assertThat(posted).containsExactly(expired, error, expired).inOrder()
        verify(persistenceLayer, never()).insertCgmSourceData(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `post commit notification cleanup retries without cancelling the Lumi history queue`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).thenReturn(PersistenceLayer.TransactionResult())
        val id = NotificationId.AIDEX_SENSOR_EXPIRED
        doThrow(IllegalStateException("notification service")).doNothing().whenever(notificationManager).dismiss(id)
        val t = 1_700_000_000_000L
        for (minute in listOf(0, -6, -5, -4, -3, -2, -1, 1, 2)) {
            reMockInput(inputDataOf(timestamp = t + minute * 60_000L))
            assertThat(worker.doWork()).isEqualTo(ListenableWorker.Result.success())
        }
        verify(notificationManager, times(2)).dismiss(id)
        verify(notificationManager, times(2)).dismiss(NotificationId.AIDEX_SIGNAL_LOST)
        verify(persistenceLayer, times(9)).insertCgmSourceData(any(), any(), any(), anyOrNull())
        verify(rxBusMock, times(3)).send(any<EventRefreshOverview>())
    }

    @Test
    fun `status storage retries both transitions and an older gap fill never clears the live warning`() = runTest {
        val local = mock<Preferences>()
        val saved = mutableListOf<Long>()
        doAnswer {
            saved.add(it.getArgument<Long>(1))
            if (saved.size % 2 == 1) throw IllegalStateException("temporary preference error")
            Unit
        }.whenever(local).put(any<LongNonPreferenceKey>(), any<Long>())
        createPlugin(local)
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).thenReturn(PersistenceLayer.TransactionResult())
        val t = 1_700_000_000_000L
        for (minute in listOf(0, -2, 0, -1, 1, 2, 3)) {
            reMockInput(inputDataOf(timestamp = t + minute * 60_000L, signalLost = minute == 0))
            assertThat(worker.doWork()).isEqualTo(ListenableWorker.Result.success())
            assertThat(aidexPlugin.hasSensorError()).isEqualTo(minute <= 0)
        }
        assertThat(saved).containsExactly(t, t, 0L, 0L).inOrder()
    }

    @Test
    fun `a cancelled alarm is not silently reported as a successful notification`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        doThrow(CancellationException("worker stopped")).whenever(notificationManager)
            .dismiss(NotificationId.AIDEX_SENSOR_EXPIRED)
        reMockInput(inputDataOf(signalLost = true))
        val error = runCatching { worker.doWork() }.exceptionOrNull()
        assertThat(error).isInstanceOf(CancellationException::class.java)
        assertThat(aidexPlugin.hasSensorError()).isTrue()
    }

    @Test
    fun `a failed refresh after commit cannot fail the next queued reading or mask a future redraw`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).thenReturn(PersistenceLayer.TransactionResult())
        doThrow(IllegalStateException("display")).doNothing().whenever(rxBusMock).send(any<EventRefreshOverview>())
        repeat(2) {
            reMockInput(inputDataOf())
            assertThat(worker.doWork()).isEqualTo(ListenableWorker.Result.success())
        }
        verify(rxBusMock, times(2)).send(any<EventRefreshOverview>())
    }

    @Test
    fun `cancellation during storage propagates and never clears a sensor fault`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        reMockInput(inputDataOf(signalLost = true))
        worker.doWork()
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).thenThrow(CancellationException("stopped"))
        reMockInput(inputDataOf(timestamp = 1_700_000_060_000L))
        assertThat(runCatching { worker.doWork() }.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
        assertThat(aidexPlugin.hasSensorError()).isTrue()
        verify(rxBusMock, never()).send(any<EventRefreshOverview>())
    }

    @Test
    fun `old NONE reading following a newer sample keeps its own time and source`() = runTest {
        aidexPlugin.setPluginEnabled(app.aaps.core.data.plugin.PluginType.BGSOURCE, true)
        val newer = 1_700_000_000_000L
        val older = newer - 405 * 60_000L
        val expected = GV(timestamp = older, value = 120.0, raw = null, noise = null, trendArrow = TrendArrow.NONE, sourceSensor = SourceSensor.AIDEX)
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).thenReturn(
            PersistenceLayer.TransactionResult(), PersistenceLayer.TransactionResult<GV>().apply { inserted.add(expected) }
        )
        assertThat(worker.doWork()).isEqualTo(ListenableWorker.Result.success())
        reMockInput(inputDataOf(timestamp = older, bgSlopeName = "NONE"))
        assertThat(worker.doWork()).isEqualTo(ListenableWorker.Result.success())
        verify(persistenceLayer).insertCgmSourceData(Sources.Aidex, listOf(expected), emptyList(), null)
        val counters = app.aaps.core.data.diagnostics.EnergyRuntimeCounters.snapshot()["counters"] as Map<*, *>
        assertThat(counters.keys).contains("aidex.ageAtLeast60s.inserted")
    }
}
