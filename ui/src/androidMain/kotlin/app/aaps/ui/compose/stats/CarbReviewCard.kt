package app.aaps.ui.compose.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import app.aaps.ui.R
import app.aaps.ui.compose.stats.viewmodels.StatsViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat

@Composable
internal fun CarbReviewCard(viewModel: StatsViewModel) {
    var days by rememberSaveable { mutableIntStateOf(4) }
    HistoryPanel(
        R.string.review_title, R.string.review_range, { archive -> viewModel.loadCarbReview(archive, days) },
        imported = { review -> review.imported }, windowDays = days,
        controls = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (n in listOf(4, 7, 14)) FilterChip(selected = n == days, onClick = { days = n },
                    label = { Text(stringResource(R.string.therapy_export_days, n)) })
            }
        }
    ) { snapshot ->
        if (snapshot.events.isEmpty()) Text(stringResource(R.string.review_empty))
        else CarbDetail(snapshot, viewModel)
    }
}

private val MealTag.textId get() = when (this) {
    MealTag.UNKNOWN -> R.string.review_tag_unknown
    MealTag.WITH_FOOD -> R.string.review_tag_with
    MealTag.WITHOUT_FOOD -> R.string.review_tag_without
    MealTag.LOW_TREATMENT -> R.string.review_tag_low
}

private val ReviewFilter.textId get() = when (this) {
    ReviewFilter.ALL -> R.string.review_filter_all
    ReviewFilter.REPEAT -> R.string.review_filter_repeat
    ReviewFilter.GAPS -> R.string.review_filter_gaps
    ReviewFilter.WITH_FOOD -> R.string.review_tag_with
    ReviewFilter.WITHOUT_FOOD -> R.string.review_tag_without
    ReviewFilter.LOW_TREATMENT -> R.string.review_tag_low
    ReviewFilter.UNKNOWN -> R.string.review_tag_unknown
}

@Composable
private fun CarbDetail(snapshot: CarbReview, vm: StatsViewModel) {
    val context = LocalContext.current.applicationContext
    var notes by remember { mutableStateOf<Map<String, MealTag>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(ReviewFilter.ALL) }
    var position by remember { mutableIntStateOf(0) }
    val color = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    LaunchedEffect(context) {
        try {
            notes = withContext(Dispatchers.IO) { ReviewNotes.read(context) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    fun tag(entry: CarbEntry) = entry.key?.let { notes?.get(it) } ?: MealTag.UNKNOWN
    val rows = snapshot.events.filter { it.matches(filter, tag(it)) }
    Text(stringResource(R.string.review_asof, vm.dateUtil.dateAndTimeString(snapshot.asOf)), style = type.bodySmall, color = color.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ReviewFilter.entries.forEach { option ->
            val known = option == ReviewFilter.ALL || option == ReviewFilter.GAPS || option == ReviewFilter.REPEAT
            FilterChip(selected = option == filter, onClick = { filter = option; position = 0 },
                enabled = !busy && (known || notes != null), label = { Text(stringResource(option.textId)) })
        }
    }
    if (failed) Text(stringResource(R.string.review_tag_error), color = color.error)
    if (rows.isEmpty()) {
        Text(stringResource(R.string.review_filtered_empty))
        return
    }
    val index = position.coerceIn(rows.indices)
    val entry = rows[index]
    val grams = NumberFormat.getNumberInstance().format(entry.grams)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { position = index + 1 }, enabled = !busy && index < rows.lastIndex, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.review_older))
        }
        Text(stringResource(R.string.review_index, index + 1, rows.size), style = type.labelLarge)
        TextButton(onClick = { position = index - 1 }, enabled = !busy && index > 0, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.review_newer))
        }
    }
    Text(stringResource(R.string.review_event, vm.dateUtil.dateAndTimeString(entry.time), grams), style = type.titleLarge)
    entry.previousMinutes?.let { minutes ->
        Text(stringResource(R.string.review_previous, minutes), style = type.bodyMedium, color = color.onSurfaceVariant)
    }
    if (entry.extended) Text(stringResource(R.string.review_extended_window, entry.durationMs / 60_000L), color = color.primary)
    if (entry.overlaps) Text(stringResource(R.string.review_overlap), color = color.primary)
    entry.laterExtended.forEach { later ->
        Text(stringResource(R.string.review_later_extended, vm.dateUtil.timeString(later.at),
            NumberFormat.getNumberInstance().format(later.grams), later.durationMs / 60_000L), style = type.bodyMedium)
    }
    Text(stringResource(R.string.review_tag_explain), style = type.bodyMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MealTag.entries.forEach { option ->
            FilterChip(selected = notes != null && tag(entry) == option,
                enabled = !busy && notes != null && entry.key != null,
                onClick = {
                    val key = entry.key
                    if (key != null && !busy) {
                        busy = true
                        failed = false
                        vm.viewModelScope.launch {
                            try {
                                notes = withContext(Dispatchers.IO) { ReviewNotes.update(context, key, option) }
                                // Keep the edited entry visible when its old tag was the active filter.
                                if (!entry.matches(filter, option)) {
                                    position = snapshot.events.indexOf(entry).coerceAtLeast(0)
                                    filter = ReviewFilter.ALL
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                busy = false
                            }
                        }
                    }
                }, label = { Text(stringResource(option.textId)) })
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    val profile = vm.profileUtil
    Text(stringResource(R.string.review_units, profile.unitLabel), style = type.titleSmall)
    if (entry.trace.isNotEmpty()) {
        val ceiling = graphCeiling(entry.trace.map { it.value })
        val low = entry.trace.minOf { it.value }
        val peak = requireNotNull(entry.observedPeak)
        val high = peak.value
        val summary = stringResource(R.string.review_span, profile.fromMgdlToStringInUnits(low), profile.fromMgdlToStringInUnits(high))
        Text(summary, style = type.bodyMedium, color = color.onSurfaceVariant)
        val origin = if (peak.imported) R.string.review_peak_archive else R.string.review_peak_time
        Text(stringResource(origin, vm.dateUtil.timeString(entry.time + peak.offsetMs)), style = type.bodyMedium)
        val archived = entry.trace.count { it.imported }
        if (archived > 0) Text(stringResource(R.string.history_lumi_count, archived))
        ChartFrame(vm, ceiling, listOf("0", "+1", "+2", "+3", "+4")) {
            Canvas(Modifier.fillMaxSize().semantics { contentDescription = summary }) {
                fun position(point: ReviewPoint) = Offset(size.width * point.offsetMs / 14_400_000f,
                    size.height * (1f - (point.value / ceiling).toFloat()))
                entry.trace.forEachIndexed { i, point ->
                    val previous = entry.trace.getOrNull(i - 1)
                    if (previous != null && point.offsetMs - previous.offsetMs <= 300_000L) {
                        drawLine(color.primary, position(previous), position(point), strokeWidth = 2.dp.toPx())
                    }
                    if (point.imported) {
                        drawCircle(color.tertiary, 3.dp.toPx(), position(point))
                        drawCircle(color.surface, 1.5.dp.toPx(), position(point))
                    } else drawCircle(color.primary, 1.7.dp.toPx(), position(point))
                    if (point === peak) drawCircle(color.onSurface, 5.dp.toPx(), position(point),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
                }
            }
        }
        Text(stringResource(R.string.review_axis), style = type.bodySmall, color = color.onSurfaceVariant)
    }
    if (entry.incomplete) Text(stringResource(R.string.review_pending), style = type.bodyMedium)
    if (entry.gaps) Text(stringResource(R.string.review_gaps), style = type.bodyMedium, color = color.error)
    Surface(shape = MaterialTheme.shapes.medium, color = color.secondaryContainer) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            entry.glucose.forEachIndexed { hour, bg ->
                Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                    val label = if (hour == 0) stringResource(R.string.review_start) else stringResource(R.string.review_minute, hour * 60)
                    Text(label, Modifier.weight(1f), style = type.bodyLarge)
                    val value = when {
                        bg == null -> stringResource(R.string.review_missing)
                        hour in entry.importedHours -> stringResource(R.string.review_lumi_value, profile.fromMgdlToStringInUnits(bg))
                        else -> profile.fromMgdlToStringInUnits(bg)
                    }
                    Text(value, style = type.titleMedium)
                }
            }
        }
    }
    Text(stringResource(R.string.review_counts, entry.normalCount, entry.smbCount), style = type.bodyLarge)
    entry.firstSmbAt?.let { first ->
        Text(stringResource(R.string.review_smb_first, vm.dateUtil.timeString(first), entry.firstHourSmbCount), style = type.bodyMedium)
    }
    Text(stringResource(R.string.review_note), style = type.bodyMedium, color = color.onSurfaceVariant)
    if (!busy) notes?.let { MealExport(rows, it) }
}
