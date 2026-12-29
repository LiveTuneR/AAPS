package app.aaps.ui.compose.overview

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.rx.weardata.WearActivityEvidence
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalDecimalFormatter
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings
import app.aaps.ui.compose.overview.graphs.GraphViewModel

/** Reuse the visible graph clock. Closing the screen stops collecting and creates no timer. */
@Composable
internal fun WatchObservations(graph: GraphViewModel) {
    val snapshot by WearActivityEvidence.phone.state.collectAsStateWithLifecycle()
    if (snapshot.heart == null && snapshot.step == null) return
    val tick by graph.nowTimestamp.collectAsStateWithLifecycle()
    val date = LocalDateUtil.current
    val fresh = snapshot.fresh(remember(snapshot, tick) { date.now() })
    val readings = listOfNotNull(
        fresh.heart?.let { stringResource(UiStrings.apex9_bpm, it.value.toInt()) },
        fresh.step?.let { stringResource(UiStrings.apex9_motion, date.timeStringWithSeconds(it.measuredAt)) }
    )
    if (readings.isNotEmpty()) {
        Text(stringResource(UiStrings.apex9_watch) + " · " + readings.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).testTag("apex9-wear-shadow"))
    }
}

@Composable
internal fun ForecastPanel(graph: GraphViewModel, info: ApexOverviewInfo) {
    val bg by graph.bgInfoState.collectAsStateWithLifecycle()
    val current = bg.bgInfo ?: return
    if (current.isOutdated) return
    val tick by graph.nowTimestamp.collectAsStateWithLifecycle()
    val date = LocalDateUtil.current
    val now = remember(tick, current.timestamp, info.decisionAt) { date.now() }
    if (current.timestamp !in 1..now) return
    val readings by graph.bgReadingsFlow.collectAsStateWithLifecycle()
    val unit = LocalProfileUtil.current.units
    val change = remember(readings, unit, current.timestamp, now) {
        observedRise(readings, unit, current.timestamp, now)
    }
    val review = info.forecast?.takeIf { it.sampleAt in (now - 420_000L)..now && it.calculatedAt <= now }
    if (change == null && review == null) return
    ForecastCard(review, change)
}

@Composable
private fun reasonText(reason: SmbDisplayReason): String = stringResource(when (reason) {
    SmbDisplayReason.NOT_ELIGIBLE -> UiStrings.apex9_inactive
    SmbDisplayReason.LOW_FORECAST -> UiStrings.apex9_low
    SmbDisplayReason.LARGE_CHANGE -> UiStrings.apex9_delta
    SmbDisplayReason.IOB_LIMIT -> UiStrings.apex9_iob
    SmbDisplayReason.WAIT -> UiStrings.apex9_interval
    SmbDisplayReason.BELOW_STEP -> UiStrings.apex9_step
    SmbDisplayReason.NO_ADDITIONAL_NEED -> UiStrings.apex9_none_required
    SmbDisplayReason.NO_REQUEST -> UiStrings.apex9_none
    SmbDisplayReason.REQUEST_ONLY -> UiStrings.apex9_request
    SmbDisplayReason.HELD -> UiStrings.apex9_held
    SmbDisplayReason.PROCESSED -> UiStrings.apex9_approved
    SmbDisplayReason.ADJUSTED -> UiStrings.apex9_adjusted
})

@Composable
internal fun ForecastCard(review: ForecastReview?, rise: Double?) {
    var open by rememberSaveable { mutableStateOf(false) }
    val state = stringResource(if (open) UiStrings.apex8_expanded else UiStrings.apex8_collapsed)
    val color = MaterialTheme.colorScheme
    val unit = LocalProfileUtil.current.units
    val formatter = LocalDecimalFormatter.current
    val title = if (rise == null) stringResource(UiStrings.apex9_forecast) else {
        val value = if (unit == GlucoseUnit.MGDL) formatter.to0Decimal(rise) else formatter.to1Decimal(rise)
        stringResource(UiStrings.apex9_rise) + "  +" + value + " " + unit.displayLabel
    }
    Surface(Modifier.fillMaxWidth().testTag("apex9-forecast"), shape = MaterialTheme.shapes.medium,
        color = if (rise != null) color.secondaryContainer else color.surfaceContainerHigh) {
        Column {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("apex9-forecast-toggle")
                    .semantics { stateDescription = state }
                    .clickable(role = Role.Button) { open = !open }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Timeline, null)
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(review?.let { reasonText(it.reason) } ?: stringResource(UiStrings.apex9_old),
                        style = MaterialTheme.typography.bodySmall)
                }
                Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            }
            if (open) Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (rise != null) Text(stringResource(UiStrings.apex9_rise_help), style = MaterialTheme.typography.bodySmall)
                if (review != null) ForecastDetails(review, showReason = false)
            }
        }
    }
}

@Composable
internal fun ForecastDetails(review: ForecastReview, showReason: Boolean = true) {
    val profile = LocalProfileUtil.current
    val unit = profile.units
    val decimal = LocalDecimalFormatter.current
    val date = LocalDateUtil.current
    val unknown = stringResource(CoreUiStrings.value_unavailable_short)
    val insulinUnit = stringResource(CoreUiStrings.insulin_unit_shortname)
    fun value(v: Double?) = v?.let { profile.fromMgdlToStringInUnits(it, unit) } ?: unknown
    fun amount(v: Double?) = v?.let { decimal.to2Decimal(it) + " " + insulinUnit } ?: unknown
    Column(Modifier.fillMaxWidth().testTag("apex9-forecast-details"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider()
        if (showReason) Text(reasonText(review.reason), style = MaterialTheme.typography.titleSmall)
        if (review.iobLimited) Text(stringResource(UiStrings.apex9_partial), style = MaterialTheme.typography.bodySmall)
        if (review.atSizeLimit) Text(stringResource(UiStrings.apex9_limit), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(UiStrings.apex9_stamp) + " " + date.timeString(review.calculatedAt) + " · " + unit.displayLabel,
            style = MaterialTheme.typography.labelLarge)
        ForecastPair(stringResource(UiStrings.apex9_sample) + " · " + date.timeString(review.sampleAt), value(review.inputMgdl))
        ForecastPair(stringResource(UiStrings.apex9_minimum), value(review.minimumMgdl))
        ForecastPair(stringResource(UiStrings.apex9_guard), value(review.guardMgdl))
        ForecastPair(stringResource(UiStrings.apex9_end), value(review.eventualMgdl))
        Text(stringResource(UiStrings.apex9_timing), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(UiStrings.apex9_near), style = MaterialTheme.typography.titleSmall)
        val minute = stringResource(UiStrings.apex9_minute)
        ForecastLine("", listOf("+15 $minute", "+30 $minute", "+60 $minute"))
        listOf("COB" to review.cob, "UAM" to review.uam, "IOB" to review.iob).forEach { (name, row) ->
            if (row != null) ForecastLine(name, listOf(row.m15, row.m30, row.m60).map { value(it?.toDouble()) })
        }
        HorizontalDivider()
        ForecastPair(stringResource(UiStrings.apex9_before), amount(review.requested))
        ForecastPair(stringResource(UiStrings.apex9_after), amount(review.processed))
        Text(stringResource(UiStrings.apex9_help), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ForecastPair(label: String, data: String) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(2.4f), style = MaterialTheme.typography.bodyMedium)
        Text(data, Modifier.weight(1f), textAlign = TextAlign.End, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun ForecastLine(label: String, columns: List<String>) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(0.8f), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        columns.forEach { text ->
            Text(text, Modifier.weight(1f), style = if (label.isEmpty()) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.End)
        }
    }
}
