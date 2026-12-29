package app.aaps.ui.compose.overview

/** Samsung Health history only. Watch data stays on its own timeline. No synthetic live events. */
internal data class ActivityRow(
    val id: String, val start: Long, val end: Long,
    val steps: Long? = null, val pulse: List<Pair<Long, Long>> = emptyList()
)

internal data class ActivityWindow(
    val steps: Long?, val stepAt: Long?, val bpm: Long?, val heartAt: Long?, val overlap: Boolean
) {
    val latest get() = listOfNotNull(stepAt, heartAt).maxOrNull()
}

/** Ephemeral cache of just the permitted half hour. A null row is a deletion. */
internal class ActivityHistory {
    private val rows = mutableMapOf<String, ActivityRow>()
    fun update(now: Long, edits: List<Pair<String, ActivityRow?>>): ActivityWindow {
        val from = now - WINDOW
        rows.entries.removeAll { it.value.end <= from || it.value.end > now }
        for ((key, row) in edits) {
            if (key.isBlank()) continue
            rows.remove(key)
            if (row == null || row.id != key || row.start <= 0 || row.end <= row.start ||
                row.end <= from || row.end > now || row.steps?.let { it < 0 } == true) continue
            rows[key] = row
            check(rows.size <= 2_000)
        }
        val blocks = rows.values.filter { it.steps != null && it.start >= from }.sortedBy { it.start }
        val overlap = blocks.zipWithNext().any { (x, y) -> x.end > y.start }
        val usable = blocks.takeIf { it.isNotEmpty() && !overlap }
        val pulse = rows.values.asSequence().flatMap { row ->
            row.pulse.asSequence().filter { (at, bpm) ->
                at > from && at in row.start..row.end && bpm > 0
            }
        }.maxByOrNull { it.first }
        return ActivityWindow(
            usable?.sumOf { checkNotNull(it.steps) }, usable?.last()?.end,
            pulse?.second, pulse?.first, overlap
        )
    }

    companion object { const val WINDOW = 30 * 60_000L }
}

/** An opportunity from the existing minute tick, never a new wakeup or a catch-up loop. */
internal class ActivityReadGate {
    private var last: Long? = null
    private var running = false
    @Synchronized fun begin(elapsedMs: Long): Boolean {
        if (running || last?.let { elapsedMs - it in 0L until 300_000L } == true) return false
        last = elapsedMs
        running = true
        return true
    }
    @Synchronized fun finish() { running = false }
    @Synchronized fun reset() { last = null }
}
