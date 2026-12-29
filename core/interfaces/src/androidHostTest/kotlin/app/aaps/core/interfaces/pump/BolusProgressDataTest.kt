package app.aaps.core.interfaces.pump

import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.keys.interfaces.TextRef
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class BolusProgressDataTest {

    private val ch: ConcentrationHelper = mock()
    private val rh: ResourceHelper = mock()
    private lateinit var sut: BolusProgressData

    @BeforeEach
    fun setup() {
        // updateProgress(delivered) computes percent from fromPump() and builds status text via
        // bolusProgressString(); echo the delivered amount so percent reaches 100% and return non-null text.
        whenever(ch.fromPump(any<PumpInsulin>(), any<Boolean>())).thenAnswer { (it.arguments[0] as PumpInsulin).cU }
        whenever(ch.bolusProgressString(any<PumpInsulin>(), any<Boolean>())).thenReturn("")
        whenever(ch.bolusProgressString(any<PumpInsulin>(), any<Double>(), any<Boolean>())).thenReturn("")
        sut = BolusProgressData(ch, TestScope())
    }

    @Test
    fun `an early stop survives queue completion and a late delivery frame`() = runTest {
        val progress = BolusProgressData(ch, backgroundScope)
        val gen = progress.start(insulin = 2.0, isSMB = false)
        val status = TextRef.Literal("Stopped")
        progress.stopPressed()
        progress.reportProgress(gen, 35, status, PumpInsulin(0.7), terminal = true)
        progress.reportProgress(gen, 100, TextRef.Literal("late"))
        progress.completeAndAutoClear(gen)
        val state = requireNotNull(progress.state.value)
        assertThat(state.percent).isEqualTo(35)
        assertThat(state.delivered).isEqualTo(PumpInsulin(0.7))
        assertThat(state.status).isEqualTo(status)
        assertThat(state.wearStatus).isEqualTo(status)
        assertThat(state.endedEarly).isTrue()
        assertThat(progress.isStopPressed).isTrue()
        advanceTimeBy(5_001)
        assertThat(progress.state.value).isNull()
    }

    @Test
    fun `late driver feedback and delayed clear cannot replace a newer bolus`() = runTest {
        val progress = BolusProgressData(ch, backgroundScope)
        val old = progress.start(insulin = 0.1, isSMB = true)
        progress.completeAndAutoClear(old)
        val gen = progress.start(insulin = 1.0, isSMB = false)
        progress.reportProgress(gen, 20, TextRef.Literal("now"))
        progress.reportProgress(old, 0, TextRef.Literal("late"), terminal = true)
        advanceTimeBy(5_001)
        val state = requireNotNull(progress.state.value)
        assertThat(state.percent).isEqualTo(20)
        assertThat(state.endedEarly).isFalse()
        assertThat(state.isSMB).isFalse()
    }

    @Test
    fun `unknown delivery keeps the last observed progress without reporting success or zero`() {
        val gen = sut.start(insulin = 2.0, isSMB = false)
        sut.reportProgress(gen, 40, TextRef.Literal("working"), PumpInsulin(0.8))
        sut.reportProgress(gen, null, TextRef.Literal("unknown"), terminal = true)
        sut.completeAndAutoClear(gen)
        val state = requireNotNull(sut.state.value)
        assertThat(state.percent).isEqualTo(40)
        assertThat(state.delivered).isEqualTo(PumpInsulin(0.8))
        assertThat(state.endedEarly).isTrue()
        assertThat(state.status).isEqualTo(TextRef.Literal("unknown"))
    }

    @Test
    fun `a fully confirmed terminal report still clears normally`() = runTest {
        val progress = BolusProgressData(ch, backgroundScope)
        val gen = progress.start(insulin = 1.0, isSMB = false)
        progress.reportProgress(gen, 100, TextRef.Literal("checking"))
        assertThat(progress.state.value?.percent).isLessThan(100)
        progress.reportProgress(gen, 100, TextRef.Literal("confirmed"), PumpInsulin(1.0), terminal = true)
        progress.reportProgress(gen, 90, TextRef.Literal("late"))
        progress.completeAndAutoClear(gen)
        assertThat(progress.state.value?.percent).isEqualTo(100)
        assertThat(progress.state.value?.endedEarly).isFalse()
        assertThat(progress.state.value?.delivered).isEqualTo(PumpInsulin(1.0))
        advanceTimeBy(5_001)
        assertThat(progress.state.value).isNull()
    }

    @Test
    fun `start returns an increasing generation token`() {
        val first = sut.start(insulin = 0.25, isSMB = true)
        val second = sut.start(insulin = 1.1, isSMB = false)
        assertThat(second).isGreaterThan(first)
    }

    /** A driver found a bolus running after an app restart: progress and Stop, as for a bolus the queue started. */
    @Test
    fun `startIfIdle shows a bolus the pump runs when nothing is shown`() {
        val generation = sut.startIfIdle(insulin = 2.0, isSMB = false)
        assertThat(generation).isNotNull()
        assertThat(sut.state.value?.insulin).isEqualTo(2.0)
        assertThat(sut.state.value?.stopDeliveryEnabled).isTrue()
    }

    /** The bolus the command queue is starting keeps its progress, and its generation still clears it. */
    @Test
    fun `startIfIdle leaves a bolus that is shown already`() {
        val queueGeneration = sut.start(insulin = 1.1, isSMB = false)
        assertThat(sut.startIfIdle(insulin = 2.0, isSMB = false)).isNull()
        assertThat(sut.state.value?.insulin).isEqualTo(1.1)
        sut.clear(queueGeneration)
        assertThat(sut.state.value).isNull()
    }

    /** The queue starts a new bolus from another thread at the same time: one of them shows, and its generation is the last one. */
    @Test
    fun `startIfIdle and start from two threads never mix their state and generation`() {
        repeat(200) {
            val data = BolusProgressData(ch, TestScope())
            var idleGeneration: Long? = null
            var queueGeneration = 0L
            val idle = Thread { idleGeneration = data.startIfIdle(insulin = 2.0, isSMB = false) }
            val queue = Thread { queueGeneration = data.start(insulin = 1.1, isSMB = false) }
            idle.start(); queue.start(); idle.join(); queue.join()
            // The queue always shows its bolus last or alone. If the driver's one came first, it is replaced and its
            // generation is older, so its clear cannot wipe the queue's bolus.
            assertThat(data.state.value?.insulin).isEqualTo(1.1)
            idleGeneration?.let { assertThat(it).isLessThan(queueGeneration) }
            idleGeneration?.let { data.clear(it) }
            assertThat(data.state.value?.insulin).isEqualTo(1.1)
        }
    }

    @Test
    fun `matching-generation clear wipes the current bolus state`() {
        val generation = sut.start(insulin = 1.1, isSMB = false)
        sut.clear(generation)
        assertThat(sut.state.value).isNull()
    }

    // Regression: an SMB (gen N) and a manual bolus (gen N+1) are both enqueued before either executes
    // (pump reconnecting). When the SMB finishes and clears with ITS generation, it must NOT wipe the
    // newer manual bolus's progress state — otherwise progress frames become no-ops and the driver reads
    // delivered = 0, raising a false BOLUS_DELIVERY_FAILED for a bolus that was fully delivered.
    @Test
    fun `stale-generation clear from an earlier SMB does not wipe a newer manual bolus`() {
        val smbGeneration = sut.start(insulin = 0.25, isSMB = true)
        val manualGeneration = sut.start(insulin = 1.1, isSMB = false)

        sut.clear(smbGeneration) // SMB finished — no-op because the manual bolus already started

        val state = sut.state.value
        assertThat(state).isNotNull()
        assertThat(state!!.insulin).isEqualTo(1.1) // still the manual bolus, not cleared
    }

    @Test
    fun `manual bolus progress still records after an earlier SMB clear`() {
        val smbGeneration = sut.start(insulin = 0.25, isSMB = true)
        sut.start(insulin = 1.1, isSMB = false)

        sut.clear(smbGeneration)               // earlier SMB clears — must be a no-op
        sut.updateProgress(PumpInsulin(1.1))   // pump reports full delivery of the manual bolus

        assertThat(sut.state.value?.delivered?.cU).isEqualTo(1.1)
        assertThat(sut.state.value?.percent).isEqualTo(100)
    }

    // Abort paths (connection timeout, cancelAllBoluses, remote Cleared) keep the unconditional clear():
    // it must still wipe the state even when a newer bolus has bumped the generation.
    @Test
    fun `unconditional clear wipes state even after a newer bolus started`() {
        val smbGeneration = sut.start(insulin = 0.25, isSMB = true)
        sut.start(insulin = 1.1, isSMB = false)

        sut.clear(smbGeneration) // stale generation — no-op
        sut.clear()              // abort-everything — must wipe regardless of generation

        assertThat(sut.state.value).isNull()
    }

    @Test
    fun `a new status text keeps the amount given`() {
        sut.start(insulin = 2.0, isSMB = false)
        sut.updateProgress(PumpInsulin(0.7))

        sut.updateProgress(35, TextRef.Literal("Stopped"))

        assertThat(sut.state.value?.delivered?.cU).isEqualTo(0.7)
        assertThat(sut.state.value?.status).isEqualTo(TextRef.Literal("Stopped"))
    }

    @Test
    fun `updateProgress is a no-op when no bolus is in progress`() {
        sut.clear() // state == null

        sut.updateProgress(PumpInsulin(0.5))

        assertThat(sut.state.value).isNull()
    }
}
