package app.aaps.wear.data

import app.aaps.core.interfaces.rx.weardata.EventData.SingleBg

// SingleBg.equals deliberately compares time and colour for sorted chart markers.
// That equivalence loses corrected readings, trends and forecasts when deciding to render.
internal fun SingleBg.sameReading(other: SingleBg): Boolean =
    this === other || (timeStamp == other.timeStamp && dataset == other.dataset && color == other.color &&
        sgv == other.sgv && sgvString == other.sgvString && glucoseUnits == other.glucoseUnits &&
        slopeArrow == other.slopeArrow && delta == other.delta && deltaDetailed == other.deltaDetailed &&
        avgDelta == other.avgDelta && avgDeltaDetailed == other.avgDeltaDetailed && sgvLevel == other.sgvLevel &&
        high == other.high && low == other.low && deltaMgdl == other.deltaMgdl && avgDeltaMgdl == other.avgDeltaMgdl &&
        id == other.id)

internal fun List<SingleBg>.sameReadings(other: List<SingleBg>): Boolean =
    this === other || (size == other.size && indices.all { this[it].sameReading(other[it]) })

internal fun ComplicationData.sameFaceContent(other: ComplicationData): Boolean =
    this === other || (copy(lastUpdateTimestamp = other.lastUpdateTimestamp) == other &&
        bgData.sameReading(other.bgData) && bgData1.sameReading(other.bgData1) && bgData2.sameReading(other.bgData2) &&
        graphData.entries.sameReadings(other.graphData.entries) &&
        treatmentData.predictions.sameReadings(other.treatmentData.predictions))

/** Repeated history from the same sync cannot make glucose fresher. Preserve the normal heartbeat
 * outside a burst and make equal-millisecond corrections distinct to DataStore. */
internal fun ComplicationData.withGraph(graph: app.aaps.core.interfaces.rx.weardata.EventData.GraphData, now: Long): ComplicationData =
    if (now - lastUpdateTimestamp in 0L..4_999L && graphData.entries.sameReadings(graph.entries)) this
    else copy(graphData = graph, lastUpdateTimestamp = updatedAt(now))

internal fun ComplicationData.withTreatments(treatments: app.aaps.core.interfaces.rx.weardata.EventData.TreatmentData, now: Long): ComplicationData =
    if (now - lastUpdateTimestamp in 0L..4_999L && treatmentData == treatments &&
        treatmentData.predictions.sameReadings(treatments.predictions)) this
    else copy(treatmentData = treatments, lastUpdateTimestamp = updatedAt(now))

internal fun ComplicationData.withBg(next: SingleBg, now: Long): ComplicationData {
    val before = when (next.dataset) {
        0 -> bgData
        1 -> bgData1
        2 -> bgData2
        else -> return this
    }
    if (now - lastUpdateTimestamp in 0L..4_999L && before.sameReading(next)) return this
    return when (next.dataset) {
        0 -> copy(bgData = next, lastUpdateTimestamp = updatedAt(now))
        1 -> copy(bgData1 = next, lastUpdateTimestamp = updatedAt(now))
        else -> copy(bgData2 = next, lastUpdateTimestamp = updatedAt(now))
    }
}

internal fun ComplicationData.updatedAt(now: Long): Long =
    if (now == lastUpdateTimestamp) now + 1L else now
