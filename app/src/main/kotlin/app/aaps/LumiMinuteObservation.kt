package app.aaps

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.smoothing.Smoothing
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.DoubleNonPreferenceKey
import app.aaps.core.keys.interfaces.IntNonPreferenceKey
import app.aaps.core.keys.interfaces.LongNonPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPS.DeltaCalculator
import app.aaps.plugins.aps.openAPSSMB.extensions.asRounded
import app.aaps.plugins.main.iob.iobCobCalculator.data.AutosensDataStoreObject
import app.aaps.plugins.smoothing.AvgSmoothingPlugin
import app.aaps.plugins.smoothing.ExponentialSmoothingPlugin
import app.aaps.plugins.smoothing.NoSmoothingPlugin
import app.aaps.plugins.smoothing.UnscentedKalmanFilterPlugin
import org.json.JSONObject

/** The private filter starts cold and cannot save its learning in the active UKF preferences. */
internal class ObservationPreferences(original: Preferences) : Preferences by original {
    override fun registerPreferences(keys: List<app.aaps.core.keys.interfaces.NonPreferenceKey>) = Unit
    override fun get(key: LongNonPreferenceKey) = 0L
    override fun get(key: IntNonPreferenceKey) = 0
    override fun get(key: DoubleNonPreferenceKey) = 0.0
    override fun put(key: LongNonPreferenceKey, value: Long) = Unit
    override fun put(key: IntNonPreferenceKey, value: Int) = Unit
    override fun put(key: DoubleNonPreferenceKey, value: Double) = Unit
}

/**
 * Independent minute-resolution glucose status. Reuses the loaded CGM history only. No live
 * autosens table, pump, command queue, dosing result, database query or scheduling timer.
 * The rolling window uses five-minute distances, so all deltas keep the normal units.
 */
internal class LumiMinuteObservation(
    private val logger: AAPSLogger,
    private val clock: DateUtil,
    private val newFilter: () -> Smoothing
) {
    private val deltas = DeltaCalculator(logger)
    private var ukf: Smoothing? = null
    private var last = 0L

    @Synchronized fun sample(head: GV, inserted: List<GV>, history: List<GV>, filter: Smoothing, uncalibrated: Boolean): JSONObject {
        val started = System.nanoTime()
        val now = clock.now()
        val t = head.timestamp
        val out = JSONObject().put("source", "LUMIFLEX").put("rawBgTimestamp", t)
            .put("stage", "MINUTE_SKIPPED").put("usedForDosing", false)
            .put("historyCount", inserted.count { it.timestamp < t })
        fun skip(reason: String) = out.put("reason", reason)
        fun valid(row: GV) = row.sourceSensor == SourceSensor.AIDEX && row.isValid && row.referenceId == null &&
            row.value.isFinite() && row.value > 0 && row.timestamp in 1..t
        if (!valid(head) || t !in (now-89_999)..now || t <= last || history.firstOrNull()?.timestamp?.let { it > t } == true ||
            inserted.none { valid(it) && it.timestamp == t && it.value == head.value }) return skip("NO_NEW_HEAD")
        last = t
        // A single missed minute does not imply a sensor change. Preserve the UKF's own
        // learning rules while a contiguous window still exists.
        if (!uncalibrated) {
            ukf = null
            return skip("CALIBRATION")
        }
        val rows = sortedMapOf<Long, GV>()
        for (r in history) {
            if (r.timestamp < t - 34 * 3600000L || !valid(r)) break
            if (rows.put(r.timestamp, r) != null) return skip("AMBIGUOUS_HISTORY")
        }
        for (r in inserted) if (valid(r)) {
            val current = rows[r.timestamp]
            if (current != null && current.value != r.value) return skip("CONFLICT")
            rows[r.timestamp] = r
        }
        if (rows.size < 6 || (1..5).count { rows.containsKey(t - it * 60_000L) } < 4) {
            ukf = null
            return skip("WARMUP")
        }
        val view = AutosensDataStoreObject().also {
            it.bgReadings = rows.values.toList().asReversed()
            it.referenceTime = t
            it.createBucketedData(logger, clock)
        }
        val points = view.bucketedData ?: return skip("EMPTY")
        if (points.size < 2 || points.first().timestamp != t || points.first().value != head.value ||
            points.first().filledGap) return skip("GRID")
        val independent = when (filter) {
            is UnscentedKalmanFilterPlugin -> ukf ?: newFilter().also { ukf = it }
            // These three implementations have no filter state. Only the private series is changed.
            is NoSmoothingPlugin, is AvgSmoothingPlugin, is ExponentialSmoothingPlugin -> filter
            else -> return skip("UNKNOWN_FILTER")
        }
        val smoothed = independent.smooth(points)
        val current = smoothed.firstOrNull() ?: return skip("EMPTY")
        if (current.timestamp != t || !current.recalculated.isFinite()) return skip("INVALID")
        val delta = deltas.calculateDeltas(smoothed)
        val status = GlucoseStatusSMB(glucose = current.recalculated, date = t, delta = delta.delta,
            shortAvgDelta = delta.shortAvgDelta, longAvgDelta = delta.longAvgDelta).asRounded()
        return out.put("stage", "LUMI_MINUTE").put("glucoseMgdl", status.glucose)
            .put("gridBeforeSmoothing", head.value).put("smoothed", current.smoothed != null)
            .put("delta", status.delta).put("shortAvgDelta", status.shortAvgDelta)
            .put("longAvgDelta", status.longAvgDelta).put("calculationMs", (System.nanoTime() - started) / 1_000_000L)
    }
}
