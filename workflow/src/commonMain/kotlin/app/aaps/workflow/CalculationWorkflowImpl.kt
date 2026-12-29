package app.aaps.workflow

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.overview.OverviewData
import app.aaps.core.interfaces.overview.graph.OverviewDataCache
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.workflow.CalculationSignalsEmitter
import app.aaps.core.interfaces.workflow.CalculationWakeLock
import app.aaps.core.interfaces.workflow.CalculationWorkflow
import app.aaps.core.interfaces.workflow.CalculationWorkflow.Companion.MAIN_CALCULATION
import app.aaps.core.interfaces.workflow.CalculationWorkflow.Companion.UPDATE_PREDICTIONS
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration

/**
 * Decides what each calculation run contains; [CalculationExecutor] decides how it is run.
 *
 * Everything here is plain Kotlin, and so is the executor, so the chain is the same on every
 * platform. Only the way the device is kept awake during a run differs, see [CalculationWakeLock].
 */
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class CalculationWorkflowImpl(
    private val aapsLogger: AAPSLogger,
    private val dateUtil: DateUtil,
    private val workflowChainData: WorkflowChainData,
    private val executor: CalculationExecutor,
    private val mainSignals: CalculationSignalsEmitter,
    // A plain factory, not a Provider: breaks the cycle OverviewDataCache → Loop → IobCobCalculator → CalculationWorkflow → OverviewDataCache.
    // Side methods that use mainCache run at runtime, never during construction.
    private val mainCacheProvider: () -> OverviewDataCache
) : CalculationWorkflow {

    private val mainCache: OverviewDataCache get() = mainCacheProvider()

    // Held across slot-write + start so both agree on which call won. Without it, two concurrent
    // runCalculation/runOnReceivedPredictions callers can interleave so the slot ends up with
    // generation N while the executor runs the phases tagged N-1 (replace honours call order, not
    // generation order - and the executor registers a run before start() returns, so the order is
    // the one taken here). The phase's generation check then fails and the calculation is silently
    // dropped. A coroutine Mutex rather than a lock: `synchronized` is JVM only, and it is held for
    // microseconds.
    private val startMutex = Mutex()
    private val progress = CalculationProgress()

    init {
        // Verify definition
        var sumPercent = 0
        for (pass in CalculationWorkflow.ProgressData.entries) sumPercent += pass.percentOfTotal
        require(sumPercent == 100)
    }

    override suspend fun stopCalculation(job: String, from: String) = executor.stop(job, from)

    override suspend fun waitForCalculationFinish(job: String, reason: String) = executor.waitForPrepare(job, reason)

    override suspend fun awaitCalculationIdle(job: String, timeout: Duration): Boolean = executor.awaitIdle(job, timeout)

    override suspend fun withIdleForDatabaseReset(timeout: Duration, reset: suspend () -> Unit): Boolean {
        // A second request must not queue another destructive operation. Keep the same mutex used
        // by all starts until the caches have been cleared. The timeout covers waiting only.
        if (!startMutex.tryLock()) return false
        try {
            if (!executor.awaitAllIdle(timeout)) return false
            reset()
            return true
        } finally {
            startMutex.unlock()
        }
    }

    override fun keepAwake(timeout: Duration): CalculationWakeLock.Held? = executor.keepAwake(timeout)

    override suspend fun runCalculation(
        job: String,
        iobCobCalculator: IobCobCalculator,
        overviewData: OverviewData,
        cache: OverviewDataCache,
        signals: CalculationSignalsEmitter,
        reason: String,
        end: Long,
        bgDataReload: Boolean,
        triggeredByNewBG: Boolean
    ) {
        aapsLogger.debug(LTag.WORKER, "Starting calculation worker: $reason to ${dateUtil.dateAndTimeAndSecondsString(end)}")

        val isMain = job == MAIN_CALCULATION
        startMutex.withLock {
            val run = progress.begin(job, signals)
            val prepare = PrepareGraphData(
                iobCobCalculator = iobCobCalculator,
                overviewData = overviewData,
                cache = cache,
                signals = run,
                reason = reason,
                end = end,
                bgDataReload = bgDataReload,
                limitDataToOldestAvailable = isMain,
                triggeredByNewBG = triggeredByNewBG,
                emitFinalProgress = !isMain,
                liveWindow = isMain
            )
            val generation = if (isMain) {
                val post = PostCalculationData(
                    overviewData = overviewData,
                    cache = cache,
                    signals = run,
                    runLoopAndWidgetPhase = true
                )
                workflowChainData.startMain(prepare, post)
            } else {
                workflowChainData.startHistory(prepare)
            }
            try {
                executor.start(job, generation, runPost = isMain, onFinished = run::finish)
            } catch (failure: Throwable) {
                run.finish()
                throw failure
            }
        }
    }

    override suspend fun runOnReceivedPredictions(overviewData: OverviewData) {
        aapsLogger.debug(LTag.WORKER, "Starting updateReceivedPredictions worker")

        startMutex.withLock {
            val generation = workflowChainData.startPredictions(
                PostCalculationData(
                    overviewData = overviewData,
                    cache = mainCache,
                    signals = mainSignals,
                    runLoopAndWidgetPhase = false
                )
            )
            executor.startPostOnly(UPDATE_PREDICTIONS, generation)
        }
    }
}

/** Progress belongs to one run. A superseded worker can still unwind after its successor starts. */
internal class CalculationProgress {
    private val lock = AapsLock()
    private val current = mutableMapOf<String, Run>()

    fun begin(job: String, target: CalculationSignalsEmitter): Run = lock.withLock {
        val run = Run(job, target)
        val old = current.put(job, run)
        if (old != null && old.target !== target) old.target.emitProgress(CalculationWorkflow.ProgressData.DRAW_FINAL, 100)
        run
    }

    inner class Run(private val job: String, val target: CalculationSignalsEmitter) : CalculationSignalsEmitter by target {
        override fun emitProgress(pass: CalculationWorkflow.ProgressData, pct: Int) = lock.withLock {
            if (current[job] === this) target.emitProgress(pass, pct)
        }

        fun finish() = lock.withLock {
            if (current[job] === this) {
                current.remove(job)
                target.emitProgress(CalculationWorkflow.ProgressData.DRAW_FINAL, 100)
            }
        }
    }
}
