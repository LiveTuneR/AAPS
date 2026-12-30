package app.aaps.receivers

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Telephony
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import app.aaps.core.interfaces.receivers.Intents
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.utils.receivers.DataInbox
import app.aaps.core.utils.receivers.Inbox
import app.aaps.plugins.source.AidexPlugin
import app.aaps.plugins.source.DexcomInbox
import app.aaps.plugins.source.GlimpPlugin
import app.aaps.plugins.source.MM640gInbox
import app.aaps.plugins.source.PatchedSiAppInbox
import app.aaps.plugins.source.PatchedSinoAppInbox
import app.aaps.plugins.source.PoctechInbox
import app.aaps.plugins.source.SyaiInbox
import app.aaps.plugins.source.TomatoPlugin
import app.aaps.plugins.source.XdripInbox
import app.aaps.plugins.source.instara.InstaraInbox
import app.aaps.plugins.sync.smsCommunicator.SmsInbox
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class DataReceiverTest : TestBase() {

    // The System Under Test
    private lateinit var dataReceiver: DataReceiver

    // Mocks for dependencies
    @Mock private lateinit var dataInbox: DataInbox
    @Mock private lateinit var fabricPrivacy: FabricPrivacy
    @Mock private lateinit var workManager: WorkManager
    @Mock private lateinit var context: Context
    @Mock private lateinit var bundle: Bundle

    @BeforeEach
    fun setUp() {
        // Manually inject mocks into the receiver instance
        dataReceiver = DataReceiver().also {
            it.aapsLogger = aapsLogger
            it.dataInbox = dataInbox
            it.fabricPrivacy = fabricPrivacy
            it.workManager = workManager
        }
    }

    private fun createIntent(action: String): Intent {
        val intent = mock<Intent>()
        whenever(intent.action).thenReturn(action)
        whenever(intent.extras).thenReturn(bundle)
        return intent
    }

    /** Asserts the given action enqueues a unique "data" work request for [workerClass]. */
    @Suppress("RestrictedApi")
    private fun assertRoutesToWorker(action: String, workerClass: Class<out ListenableWorker>) {
        dataReceiver.processIntent(context, createIntent(action))

        val captor = argumentCaptor<OneTimeWorkRequest>()
        verify(workManager).enqueueUniqueWork(eq("data"), eq(ExistingWorkPolicy.APPEND_OR_REPLACE), captor.capture())
        assertThat(captor.firstValue.workSpec.workerClassName).isEqualTo(workerClass.name)
        // Expedited, so a plain job quota that other work used up cannot keep a new BG waiting.
        assertThat(captor.firstValue.workSpec.expedited).isTrue()
    }

    // ---- Inbox routing ----

    @Test
    fun `xdrip BG estimate routes to XdripInbox`() {
        dataReceiver.processIntent(context, createIntent(Intents.ACTION_NEW_BG_ESTIMATE))
        verify(dataInbox).putAndEnqueue(eq(XdripInbox), eq(bundle))
    }

    @Test
    fun `SMS_RECEIVED routes to SmsInbox`() {
        dataReceiver.processIntent(context, createIntent(Telephony.Sms.Intents.SMS_RECEIVED_ACTION))
        verify(dataInbox).putAndEnqueue(eq(SmsInbox), eq(bundle))
    }

    @Test
    fun `DEXCOM_BG routes to DexcomInbox`() {
        dataReceiver.processIntent(context, createIntent(Intents.DEXCOM_BG))
        verify(dataInbox).putAndEnqueue(eq(DexcomInbox), eq(bundle))
    }

    @Test
    fun `DEXCOM_G7_BG routes to DexcomInbox`() {
        dataReceiver.processIntent(context, createIntent(Intents.DEXCOM_G7_BG))
        verify(dataInbox).putAndEnqueue(eq(DexcomInbox), eq(bundle))
    }

    /** These apps send a JSON text of any length, and WorkManager refuses more than 10 KB of inline data. */
    @ParameterizedTest(name = "{0} routes to an inbox")
    @MethodSource("inboxRoutes")
    fun `source with a JSON text routes to its inbox`(action: String, slot: Inbox<Bundle>) {
        dataReceiver.processIntent(context, createIntent(action))
        verify(dataInbox).putAndEnqueue(eq(slot), eq(bundle))
        verify(workManager, never()).enqueueUniqueWork(any(), any(), any<OneTimeWorkRequest>())
    }

    // ---- Inline-Data worker routing ----

    @ParameterizedTest(name = "{0} routes to {1}")
    @MethodSource("inlineRoutes")
    fun `inline source action routes to the correct worker`(action: String, workerClass: Class<out ListenableWorker>) {
        assertRoutesToWorker(action, workerClass)
    }

    @Test
    fun `inline source action does not touch the inbox`() {
        dataReceiver.processIntent(context, createIntent(Intents.GLIMP_BG))
        verify(dataInbox, never()).putAndEnqueue(any(), any())
    }

    @Test
    fun `inbox action does not enqueue inline work`() {
        dataReceiver.processIntent(context, createIntent(Intents.ACTION_NEW_BG_ESTIMATE))
        verify(workManager, never()).enqueueUniqueWork(any(), any(), any<OneTimeWorkRequest>())
    }

    @Test
    @Suppress("RestrictedApi")
    fun `Lumiflex diagnostic timestamps cannot replace the original reading time`() {
        val sample = System.currentTimeMillis() - 300000L
        val source = "com.microtechmd.cgms.aidex.SourceApp"
        val sent = "com.microtechmd.cgms.aidex.SentAt"
        whenever(bundle.getString(source)).thenReturn("Lumiflex")
        whenever(bundle.getLong(sent, 0L)).thenReturn(sample + 17000L)
        whenever(bundle.containsKey(Intents.AIDEX_TIMESTAMP)).thenReturn(true)
        whenever(bundle.getLong(Intents.AIDEX_TIMESTAMP)).thenReturn(sample)
        whenever(bundle.getLong(Intents.AIDEX_TIMESTAMP, 0L)).thenReturn(sample)
        dataReceiver.processIntent(context, createIntent(Intents.AIDEX_NEW_BG_ESTIMATE))
        val captor = argumentCaptor<OneTimeWorkRequest>()
        verify(workManager).enqueueUniqueWork(eq("data"), eq(ExistingWorkPolicy.APPEND_OR_REPLACE), captor.capture())
        val request = captor.firstValue.workSpec
        assertThat(request.workerClassName).isEqualTo(AidexPlugin.AidexWorker::class.java.name)
        assertThat(request.expedited).isTrue()
        assertThat(request.input.getLong(Intents.AIDEX_TIMESTAMP, 0L)).isEqualTo(sample)
        assertThat(request.input.keyValueMap.keys).containsNoneOf(sent, source)
        val metrics = app.aaps.core.data.diagnostics.EnergyRuntimeCounters.snapshot()["durations"] as Map<*, *>
        assertThat(metrics.keys).contains("lumiflex.sampleToSend")
        assertThat(metrics.keys).contains("lumiflex.sendToReceive")
    }

    @Test
    @Suppress("RestrictedApi")
    fun lumiRC6KeepsOnlyTheKindAndHeadInAdditionToTheSample() {
        val now = System.currentTimeMillis() - 3_000
        val prefix = "com.microtechmd.cgms.aidex."
        whenever(bundle.getString(prefix + "SourceApp")).thenReturn("Lumiflex")
        whenever(bundle.getString(prefix + "SampleKind")).thenReturn("history")
        whenever(bundle.getLong(prefix + "LiveTime", 0L)).thenReturn(now)
        whenever(bundle.containsKey(Intents.AIDEX_TIMESTAMP)).thenReturn(true)
        whenever(bundle.getLong(Intents.AIDEX_TIMESTAMP)).thenReturn(now - 60_000)
        dataReceiver.processIntent(context, createIntent(Intents.AIDEX_NEW_BG_ESTIMATE))
        val captor = argumentCaptor<OneTimeWorkRequest>()
        verify(workManager).enqueueUniqueWork(eq("data"), eq(ExistingWorkPolicy.APPEND_OR_REPLACE), captor.capture())
        val data = captor.firstValue.workSpec.input
        assertThat(data.getLong(Intents.AIDEX_TIMESTAMP, 0)).isEqualTo(now - 60_000)
        assertThat(data.getLong(AidexPlugin.LUMI_HEAD, 0)).isEqualTo(now)
        assertThat(data.getString(AidexPlugin.LUMI_KIND)).isEqualTo("history")
        assertThat(data.keyValueMap.keys).containsNoneOf(prefix + "SentAt", prefix + "SourceApp")
    }

    @Test
    @Suppress("RestrictedApi")
    fun `Lumi RC5 live plus six historical readings keep distinct times and no sender identity in the queue`() {
        val t = System.currentTimeMillis() - 3_000L
        val ages = listOf(0, 7, 6, 5, 4, 3, 2)
        val source = "com.microtechmd.cgms.aidex.SourceApp"
        val sent = "com.microtechmd.cgms.aidex.SentAt"
        whenever(bundle.getString(source)).thenReturn("Lumiflex")
        whenever(bundle.getLong(sent, 0L)).thenReturn(t + 100L)
        whenever(bundle.getString(Intents.AIDEX_BG_TYPE)).thenReturn("mg/dl")
        for (age in ages) {
            val time = t - age * 60_000L
            whenever(bundle.getLong(Intents.AIDEX_TIMESTAMP)).thenReturn(time)
            whenever(bundle.getLong(Intents.AIDEX_TIMESTAMP, 0L)).thenReturn(time)
            whenever(bundle.getDouble(Intents.AIDEX_BG_VALUE)).thenReturn(125.0 - age)
            whenever(bundle.getString(Intents.AIDEX_BG_SLOPE_NAME)).thenReturn(if (age == 0) "Flat" else "NONE")
            dataReceiver.processIntent(context, createIntent("com.microtechmd.cgms.aidex.action.BgEstimate"))
        }
        val captor = argumentCaptor<OneTimeWorkRequest>()
        verify(workManager, times(ages.size)).enqueueUniqueWork(eq("data"), eq(ExistingWorkPolicy.APPEND_OR_REPLACE), captor.capture())
        captor.allValues.zip(ages).forEach { (request, age) ->
            val work = request.workSpec
            assertThat(work.workerClassName).isEqualTo(AidexPlugin.AidexWorker::class.java.name)
            assertThat(work.expedited).isTrue()
            val input = work.input
            assertThat(input.getLong("com.microtechmd.cgms.aidex.Time", 0L)).isEqualTo(t - age * 60_000L)
            assertThat(input.getString("com.microtechmd.cgms.aidex.BgType")).isEqualTo("mg/dl")
            assertThat(input.getDouble("com.microtechmd.cgms.aidex.BgValue", 0.0)).isEqualTo(125.0 - age)
            assertThat(input.getString("com.microtechmd.cgms.aidex.BgSlopeName")).isEqualTo(if (age == 0) "Flat" else "NONE")
            assertThat(input.getBoolean(AidexPlugin.LUMI_CHANNEL, false)).isTrue()
            assertThat(input.keyValueMap.keys).containsNoneOf(source, sent, Intents.AIDEX_SENSOR_ID, Intents.AIDEX_TRANSMITTER_SN)
        }
        verify(bundle, never()).keySet()
    }

    @Test
    @Suppress("RestrictedApi")
    fun `unreadable AiDEX tokens do not become valid units or prevent the fault flag reaching the worker`() {
        whenever(bundle.getString(Intents.AIDEX_BG_TYPE)).thenReturn("mg/dl" + " ".repeat(12000))
        whenever(bundle.getString(Intents.AIDEX_BG_SLOPE_NAME)).thenReturn("X".repeat(12000))
        whenever(bundle.getBoolean(Intents.EXTRA_SIGNAL_LOST)).thenReturn(true)
        dataReceiver.processIntent(context, createIntent(Intents.AIDEX_NEW_BG_ESTIMATE))
        val captor = argumentCaptor<OneTimeWorkRequest>()
        verify(workManager).enqueueUniqueWork(eq("data"), eq(ExistingWorkPolicy.APPEND_OR_REPLACE), captor.capture())
        val input = captor.firstValue.workSpec.input
        assertThat(input.getString(Intents.AIDEX_BG_TYPE)).isNull()
        assertThat(input.getString(Intents.AIDEX_BG_SLOPE_NAME)).isNull()
        assertThat(input.getBoolean(Intents.EXTRA_SIGNAL_LOST, false)).isTrue()
    }

    @Test
    fun `missing or invalid Lumiflex metadata never intercepts the live reading`() {
        whenever(bundle.getString("com.microtechmd.cgms.aidex.SourceApp")).thenReturn("Lumiflex")
        whenever(bundle.getLong("com.microtechmd.cgms.aidex.SentAt", 0L)).thenReturn(Long.MAX_VALUE)
        whenever(bundle.getLong(Intents.AIDEX_TIMESTAMP, 0L)).thenReturn(1L)
        assertRoutesToWorker(Intents.AIDEX_NEW_BG_ESTIMATE, AidexPlugin.AidexWorker::class.java)
    }

    // ---- Guard rails ----

    @Test
    fun `no bundle is a no-op`() {
        // Intent with no extras attached
        dataReceiver.processIntent(context, Intent(Intents.ACTION_NEW_BG_ESTIMATE))
        verify(dataInbox, never()).putAndEnqueue(any(), any())
        verify(workManager, never()).enqueueUniqueWork(any(), any(), any<OneTimeWorkRequest>())
    }

    @Test
    fun `unknown action does not touch the inbox or enqueue work`() {
        dataReceiver.processIntent(context, createIntent("some.unknown.ACTION"))
        verify(dataInbox, never()).putAndEnqueue(any(), any())
        verify(workManager, never()).enqueueUniqueWork(any(), any(), any<OneTimeWorkRequest>())
    }

    companion object {

        @JvmStatic
        fun inboxRoutes(): List<Arguments> = listOf(
            Arguments.of(Intents.POCTECH_BG, PoctechInbox),
            Arguments.of(Intents.NS_EMULATOR, MM640gInbox),
            Arguments.of(Intents.OTTAI_APP, SyaiInbox),
            Arguments.of(Intents.OTTAI_APP_CN, SyaiInbox),
            Arguments.of(Intents.SYAI_APP, SyaiInbox),
            Arguments.of(Intents.SI_APP, PatchedSiAppInbox),
            Arguments.of(Intents.SIB_APP, PatchedSiAppInbox),
            Arguments.of(Intents.SINO_APP, PatchedSinoAppInbox),
            Arguments.of(Intents.INSTARA_APP, InstaraInbox),
        )

        @JvmStatic
        fun inlineRoutes(): List<Arguments> = listOf(
            Arguments.of(Intents.GLIMP_BG, GlimpPlugin.GlimpWorker::class.java),
            Arguments.of(Intents.TOMATO_BG, TomatoPlugin.TomatoWorker::class.java),
            Arguments.of(Intents.AIDEX_NEW_BG_ESTIMATE, AidexPlugin.AidexWorker::class.java),
        )
    }
}
