package app.aaps.core.interfaces.rx.weardata

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Observation only. No sensor registration, polling, writes to HR/SC, Rx events or therapy hooks.
 * The reference is local to this process and one watch. Never add overlapping step windows.
 */
class WearActivityEvidence {
    data class Sample(
        val measuredAt: Long, val sentAt: Long, val receivedAt: Long, val value: Double, val duration: Long = 0L
    ) {
        fun current(now: Long): Boolean =
            measuredAt > 0 && measuredAt <= sentAt && sentAt <= receivedAt &&
                receivedAt <= now && now - measuredAt < 120_000L
    }

    enum class Motion { INSUFFICIENT, STEP, STEP_AND_PULSE, PULSE_ONLY, RECOVERY }
    data class Snapshot(
        val heart: Sample? = null, val step: Sample? = null,
        val reference: Int? = null, val elevatedAt: Long? = null
    ) {
        fun fresh(now: Long): Snapshot {
            val hr = heart?.takeIf { it.current(now) }
            val movement = step?.takeIf { it.current(now) }
            return Snapshot(hr, movement, reference?.takeIf { hr != null },
                elevatedAt?.takeIf { hr != null && now - it in 0L..300_000L })
        }

        // Exploratory labels only. No step signal is not proof of rest or absence of movement.
        val motion: Motion get() {
            val high = heart != null && reference != null && heart.value >= reference + 20
            return when {
                step != null && high -> Motion.STEP_AND_PULSE
                step != null -> Motion.STEP
                high -> Motion.PULSE_ONLY
                heart != null && reference != null && elevatedAt != null &&
                    heart.measuredAt > elevatedAt && heart.value <= reference + 10 -> Motion.RECOVERY
                else -> Motion.INSUFFICIENT
            }
        }
    }

    private data class Source(val node: String, val model: String, val heart: Boolean)
    private val latest = MutableStateFlow(Snapshot())
    val state = latest.asStateFlow()
    // One writer, the collector of the merged observation streams.
    private var node: String? = null
    private var model: String? = null
    private val quietPulse = ArrayDeque<Sample>()

    fun clear() {
        latest.value = Snapshot()
        node = null
        model = null
        quietPulse.clear()
    }

    fun accept(event: EventData, receivedAt: Long): Sample? {
        val sample: Sample
        val source: Source
        when (event) {
            is EventData.ActionHeartRate -> {
                if (!event.beatsPerMinute.isFinite() || event.beatsPerMinute <= 0.0 || event.duration <= 0) return null
                sample = Sample(event.lastSampleAt, event.timestamp, receivedAt, event.beatsPerMinute, event.duration)
                source = Source(event.sourceNodeId, event.device, true)
            }
            is EventData.ActionStepsRate -> {
                // Older peers send six overlapping rows. Use the finished 5-min window once.
                if (event.duration != 300_000L || event.steps5min < 0) return null
                sample = Sample(event.lastStepAt, event.timestamp, receivedAt, event.steps5min.toDouble(), event.duration)
                source = Source(event.sourceNodeId, event.device, false)
            }
            else -> return null
        }
        if (!sample.current(receivedAt) || source.node.isBlank()) return null
        val same = node == source.node && model == source.model
        val prev = if (same) latest.value else Snapshot()
        val previous = if (source.heart) prev.heart else prev.step
        if (previous != null && sample.measuredAt <= previous.measuredAt && previous.receivedAt <= receivedAt) return null
        node = source.node
        model = source.model
        if (!same || quietPulse.lastOrNull()?.let { receivedAt - it.receivedAt !in 0L..3_600_000L } == true)
            quietPulse.clear()
        while (quietPulse.isNotEmpty() && receivedAt - quietPulse.first().measuredAt >= 3_600_000L)
            quietPulse.removeFirst()
        val next = if (source.heart) prev.copy(heart = sample) else prev.copy(step = sample)
        val fresh = next.fresh(receivedAt)
        // Compare with the lower quartile of previous minutes, never with a future sample.
        val reference = if (quietPulse.size >= 5) quietPulse.map { it.value }.sorted()[quietPulse.size / 4].toInt() else null
        val elevated = if (source.heart && reference != null && sample.value >= reference + 20) sample.measuredAt
            else fresh.elevatedAt
        if (source.heart && fresh.step == null && elevated == null &&
            (quietPulse.lastOrNull()?.let { sample.measuredAt - it.measuredAt >= 45_000L } != false)) {
            if (quietPulse.size == 30) quietPulse.removeFirst()
            quietPulse.addLast(sample)
        }
        latest.value = next.copy(reference = reference, elevatedAt = elevated)
        return sample
    }

    companion object {
        val phone = WearActivityEvidence()
    }
}
