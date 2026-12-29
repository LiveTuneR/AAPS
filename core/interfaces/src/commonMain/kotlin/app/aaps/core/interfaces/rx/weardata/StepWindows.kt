package app.aaps.core.interfaces.rx.weardata

import app.aaps.core.interfaces.rx.weardata.EventData.ActionStepsRate

/** All six legacy rows describe the same sample. Only the duration and sample marker vary. */
object StepWindows {
    val minutes = listOf(5, 10, 15, 30, 60, 180)

    private fun row(first: ActionStepsRate, window: Int): ActionStepsRate =
        first.copy(duration = window * 60_000L, lastStepAt = if (window == 5) first.lastStepAt else 0,
            allStepWindows = false).also { it.sourceNodeId = first.sourceNodeId }

    fun forTransport(rows: List<ActionStepsRate>, supported: Boolean): List<ActionStepsRate> {
        if (!supported || rows.size != minutes.size) return rows
        val first = rows.first()
        if (rows.indices.any { i -> rows[i].sourceNodeId != first.sourceNodeId || rows[i] != row(first, minutes[i]) })
            return rows
        return listOf(first.copy(allStepWindows = true).also { it.sourceNodeId = first.sourceNodeId })
    }

    fun expand(sample: ActionStepsRate): List<ActionStepsRate> {
        if (!sample.allStepWindows) return listOf(sample)
        if (sample.duration != 300_000L || sample.timestamp <= 0L) return emptyList()
        return minutes.map { row(sample, it) }
    }
}
