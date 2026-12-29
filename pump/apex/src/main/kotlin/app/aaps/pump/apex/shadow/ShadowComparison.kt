package app.aaps.pump.apex.shadow

import app.aaps.pump.apex.ApexService
import org.joda.time.DateTimeZone
import org.joda.time.LocalDate
import kotlin.math.abs

internal enum class Verdict {
    BASELINE, COMPARABLE, BOLUS_PENDING, MISSING_ROWS, CLOCK, GAP, RESET, BUSY, UNAVAILABLE, INVALID, STATUS, UNSUPPORTED, ERROR
}

internal data class Pulse(
    val wall: Long, val elapsed: Long, val generation: Long, val protocol: Int, val zone: DateTimeZone,
    val pumpTime: Long, val statusSteps: Int, val suspended: Boolean
) {
    val minute get() = wall - wall % MINUTE_MS
}

internal data class Observation(
    val pulse: Pulse,
    val verdict: Verdict,
    val top: ShadowDay? = null,
    val from: Long? = null,
    val movement: Steps? = null,
    val local: LocalReading? = null,
    val midnight: Boolean = false
) {
    val units get() = local as? LocalReading.Units
    private val step get() = units?.let { it.concentration * ApexService.APEX_DOSE_STEP_U }
    val basal get() = movement?.let { count -> step?.times(count.basal) }
    val bolus get() = movement?.let { count -> step?.times(count.bolus) }
    val basalDelta get() = basal?.minus(units!!.basal)
    val bolusDelta get() = bolus?.minus(units!!.bolus)
}

/** One instance per opt-in and pump. No mark survives a process restart or link change. */
internal class ShadowComparison {
    private var anchor: Pulse? = null
    private var mark: ShadowMark? = null

    suspend fun compare(
        pulse: Pulse, days: List<ShadowDay>?, read: suspend (Long, Long) -> LocalReading
    ): Observation {
        val today = days?.firstOrNull()
        val at = pulse.minute
        val prev = anchor
        val start = mark
        fun begin(verdict: Verdict): Observation {
            mark = today?.let { ShadowMark(at, it) }
            anchor = pulse
            return Observation(pulse, verdict, today)
        }

        if (today?.date == null) return Observation(pulse, Verdict.INVALID)
        if (abs(pulse.pumpTime - pulse.wall) > 90_000L ||
            today.date != LocalDate(pulse.pumpTime, pulse.zone) || today.date != LocalDate(pulse.wall, pulse.zone)) {
            anchor = null
            mark = null
            return Observation(pulse, Verdict.CLOCK, today)
        }
        // The last V1 was read BEFORE the day counters. Do not mix snapshots taken
        // during a portion or around an external bolus. Wait for another quiet heartbeat.
        if (today.steps.total != pulse.statusSteps) return Observation(pulse, Verdict.STATUS, today)
        if (prev == null || start == null) return begin(Verdict.BASELINE)
        if (prev.generation != pulse.generation || prev.protocol != pulse.protocol) return begin(Verdict.RESET)
        val elapsed = pulse.elapsed - prev.elapsed
        if (prev.zone != pulse.zone || prev.zone.getOffset(prev.wall) != pulse.zone.getOffset(pulse.wall) ||
            elapsed < 0 || abs(pulse.wall - prev.wall - elapsed) > 3_000L ||
            abs(pulse.pumpTime - prev.pumpTime - elapsed) > 30_000L) return begin(Verdict.CLOCK)
        if (at - start.at > MAX_SPAN_MS) return begin(Verdict.GAP)
        val step = counterStep(start, at, days)
        when (step) {
            CounterStep.Wait -> return Observation(pulse, Verdict.BUSY, today)
            CounterStep.Postpone -> return Observation(pulse, Verdict.INVALID, today)
            CounterStep.Restart -> return begin(Verdict.RESET)
            is CounterStep.Close -> {
                val local = read(start.at, at)
                val result = Observation(pulse, Verdict.COMPARABLE, today, start.at, step.moved, local, step.midnight)
                // Never lose a bolus mismatch. Show it as provisional and compare from the
                // same mark again on the next heartbeat, instead of counting the span twice.
                if (local !is LocalReading.Units) return result.copy(verdict = Verdict.MISSING_ROWS)
                if (abs(result.bolusDelta!!) > 0.000001) return result.copy(verdict = Verdict.BOLUS_PENDING)
                anchor = pulse
                mark = step.next
                return result
            }
        }
    }
}

/** Throttle only on incoming heartbeats. Unsupported or silent replies never start a polling loop. */
internal class ShadowCadence {
    private var lastAttempt: Long? = null
    private var misses = 0

    fun due(elapsed: Long): Boolean {
        val wait = if (misses >= 3) 30 * MINUTE_MS else 90_000L
        if (lastAttempt?.let { elapsed - it in 0 until wait } == true) return false
        lastAttempt = elapsed
        return true
    }

    fun received(valid: Boolean) { misses = if (valid) 0 else misses + 1 }
}
