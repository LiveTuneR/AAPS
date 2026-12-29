package app.aaps.plugins.source

import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.keys.BooleanKey
import app.aaps.core.utils.receivers.DataInbox
import app.aaps.shared.tests.TestBaseWithProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class PatchedSiAppWorkerTest : TestBaseWithProfile() {

    private lateinit var worker: PatchedSiAppPlugin.PatchedSiAppWorker
    @Mock lateinit var patchedSiAppPlugin: PatchedSiAppPlugin
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var workerParameters: WorkerParameters
    @Mock lateinit var dataInbox: DataInbox

    @BeforeEach
    fun setupMock() {
        worker = PatchedSiAppPlugin.PatchedSiAppWorker(context, workerParameters, aapsLogger, fabricPrivacy, patchedSiAppPlugin, persistenceLayer, dataInbox)
    }

    @Test
    fun `When plugin disabled then return success`() {
        runTest {
            whenever(patchedSiAppPlugin.isEnabled()).thenReturn(false)

            val result = worker.doWork()

            Assertions.assertEquals(ListenableWorker.Result.success(workDataOf("Result" to "Plugin not enabled")), result)
            verify(persistenceLayer, never()).insertCgmSourceData(any(), any(), any(), any())
        }
    }

    @Test
    fun `When plugin enabled then insert data`() {
        val timestamp = (now - 60000)
        runTest {
            whenever(patchedSiAppPlugin.isEnabled()).thenReturn(true)
            whenever(preferences.get(BooleanKey.BgSourceCreateSensorChange)).thenReturn(true)
            whenever(persistenceLayer.insertCgmSourceData(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())).thenReturn(PersistenceLayer.TransactionResult())
            val bundles = received(
                "collection" to "entries",
                "data" to JSONArray()
                    .put(
                        JSONObject()
                            .put("type", "sgv")
                            .put("date", timestamp)
                            .put("sgv", 150.0)
                            .put("direction", "FortyFiveDown")
                    )
                    .put(
                        JSONObject()
                            .put("type", "something")
                    )
                    .toString()
            )
            whenever(dataInbox.drain(eq(PatchedSiAppInbox))).thenReturn(bundles)

            val result = worker.doWork()

            Assertions.assertEquals(ListenableWorker.Result.success(), result)
            val expectedGv = GV(
                timestamp = timestamp,
                value = 150.0,
                raw = null,
                noise = null,
                trendArrow = TrendArrow.FORTY_FIVE_DOWN,
                sourceSensor = SourceSensor.SIBIONIC_UNKNOWN
            )
            verify(persistenceLayer).insertCgmSourceData(Sources.SiBionic, listOf(expectedGv), emptyList(), null)
        }
    }

    @Test
    fun `a damaged SI history item does not discard its healthy neighbours`() = runTest {
        whenever(patchedSiAppPlugin.isEnabled()).thenReturn(true)
        whenever(persistenceLayer.insertCgmSourceData(any(), any(), any(), anyOrNull())).thenReturn(PersistenceLayer.TransactionResult())
        val t = 1_700_000_000_000L
        val valid = JSONObject().put("type", "sgv").put("date", t).put("sgv", 120).put("direction", "Flat")
        val data = JSONArray().put(valid).put(JSONObject().put("type", "sgv")).put(valid)
            .put(JSONObject().put("type", "sgv").put("date", t - 60_000).put("sgv", 118))
        val inbox = received("collection" to "entries", "data" to data.toString())
        whenever(dataInbox.drain(eq(PatchedSiAppInbox))).thenReturn(inbox)
        Assertions.assertEquals(ListenableWorker.Result.success(), worker.doWork())
        fun expected(time: Long, value: Double, trend: TrendArrow) =
            GV(timestamp = time, value = value, raw = null, noise = null, trendArrow = trend, sourceSensor = SourceSensor.SIBIONIC_UNKNOWN)
        verify(persistenceLayer).insertCgmSourceData(Sources.SiBionic,
            listOf(expected(t - 60_000, 118.0, TrendArrow.NONE), expected(t, 120.0, TrendArrow.FLAT)), emptyList(), null)
    }

    @Test
    fun `bad timestamps conflicting duplicates and nonpositive SI values never reach storage`() = runTest {
        whenever(patchedSiAppPlugin.isEnabled()).thenReturn(true)
        val t = 1_700_000_000_000L
        fun point(time: Long, value: Any) = JSONObject().put("type", "sgv").put("date", time).put("sgv", value).put("direction", "Flat")
        val data = JSONArray().put(point(t, 110)).put(point(t, 200)).put(point(t, 110))
            .put(point(t - 1000, "NaN")).put(point(t - 2000, 0)).put(point(t / 1000, 123)).put(point(Long.MAX_VALUE, 135))
        val inbox = received("collection" to "entries", "data" to data.toString())
        whenever(dataInbox.drain(eq(PatchedSiAppInbox))).thenReturn(inbox)
        worker.doWork()
        verify(persistenceLayer, never()).insertCgmSourceData(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `When collection is missing then return failure`() {
        runTest {
            whenever(patchedSiAppPlugin.isEnabled()).thenReturn(true)
            val bundles = received("wrong" to "data")
            whenever(dataInbox.drain(eq(PatchedSiAppInbox))).thenReturn(bundles)

            val result = worker.doWork()

            Assertions.assertEquals(ListenableWorker.Result.failure(workDataOf("Error" to "missing collection")), result)
        }
    }

    @Test
    fun `When no entries return failure`() {
        runTest {
            whenever(patchedSiAppPlugin.isEnabled()).thenReturn(true)
            val bundles = received("collection" to "something_else")
            whenever(dataInbox.drain(eq(PatchedSiAppInbox))).thenReturn(bundles)

            val result = worker.doWork()

            Assertions.assertEquals(ListenableWorker.Result.failure(workDataOf("Error" to "missing input data")), result)
        }
    }

    @Test
    fun `When the worker is stopped then the data goes back to the inbox`() {
        runTest {
            val bundles = received(
                "collection" to "entries",
                "data" to JSONArray()
                    .put(JSONObject().put("type", "sgv").put("date", now).put("sgv", 150.0).put("direction", "Flat"))
                    .toString()
            )
            whenever(patchedSiAppPlugin.isEnabled()).thenReturn(true)
            whenever(dataInbox.drain(eq(PatchedSiAppInbox))).thenReturn(bundles)
            whenever(persistenceLayer.insertCgmSourceData(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()))
                .thenThrow(CancellationException("stopped"))

            val thrown = runCatching { worker.doWork() }.exceptionOrNull()

            Assertions.assertTrue(thrown is CancellationException)
            verify(dataInbox).requeue(eq(PatchedSiAppInbox), eq(bundles))
        }
    }
}
