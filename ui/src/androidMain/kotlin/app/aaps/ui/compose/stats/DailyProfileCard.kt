package app.aaps.ui.compose.stats

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.aaps.core.ui.compose.AapsCard
import app.aaps.ui.R
import app.aaps.ui.compose.stats.viewmodels.StatsViewModel
import kotlinx.coroutines.CancellationException
import java.time.format.DateTimeFormatter

/** Archive data is opt-in for each card. Never retain a previous result across source changes. */
@Composable
internal fun <T : Any> HistoryPanel(
    @StringRes title: Int,
    @StringRes subtitle: Int,
    load: suspend (Context?) -> T,
    imported: (T) -> Int,
    windowDays: Int? = null,
    controls: (@Composable () -> Unit)? = null,
    content: @Composable (T) -> Unit
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val description = stringResource(if (open) R.string.review_expanded else R.string.review_collapsed)
    AapsCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp)
                .semantics { stateDescription = description }
                .clickable(role = Role.Button) { open = !open }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(subtitle), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null)
        }
        if (open) {
            var archive by remember { mutableStateOf(false) }
            val serial by HistoryArchive.revision.collectAsStateWithLifecycle()
            val sourceRevision = if (archive) serial else 0
            val owner = LocalLifecycleOwner.current
            val context = LocalContext.current.applicationContext
            var revision by remember { mutableIntStateOf(0) }
            var data by remember(archive, revision, sourceRevision, windowDays) { mutableStateOf<T?>(null) }
            var failed by remember(archive, revision, sourceRevision, windowDays) { mutableStateOf(false) }
            val latestLoad by rememberUpdatedState(load)
            LaunchedEffect(owner, archive, revision, sourceRevision, windowDays) {
                owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    failed = false
                    data = null
                    try {
                        data = latestLoad(if (archive) context else null)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failed = true
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                controls?.invoke()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.history_lumi_toggle), Modifier.weight(1f))
                    val label = stringResource(R.string.history_lumi_toggle)
                    Switch(checked = archive, onCheckedChange = { archive = it }, modifier = Modifier.semantics { contentDescription = label })
                }
                val result = data
                when {
                    failed -> Text(stringResource(R.string.review_error), color = MaterialTheme.colorScheme.error)
                    result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> {
                        if (archive) Text(stringResource(R.string.history_lumi_count, imported(result)), style = MaterialTheme.typography.bodyMedium)
                        content(result)
                    }
                }
                if (failed || result != null) {
                    TextButton(onClick = { revision++ }, modifier = Modifier.align(Alignment.End)) {
                        Text(stringResource(R.string.review_refresh))
                    }
                }
            }
        }
    }
}

@Composable
internal fun DailyProfileCard(vm: StatsViewModel) {
    HistoryPanel(
        R.string.daily_agp_title, R.string.daily_agp_period, vm::loadDailyProfile,
        imported = { profile -> profile.coverage.sumOf { it.imported } }
    ) { profile ->
        val formatter = DateTimeFormatter.ofPattern("dd.MM")
        val days = profile.coverage
        val colors = MaterialTheme.colorScheme
        val text = MaterialTheme.typography
        var step by rememberSaveable { mutableIntStateOf(30) }
        var minute by rememberSaveable { mutableIntStateOf(720) }
        val slots = profile.intervals.getValue(step)
        val index = minute / step
        val current = slots[index]
        val units = vm.profileUtil
        Text(stringResource(R.string.daily_agp_dates, formatter.format(days.first().day), formatter.format(days.last().day),
            days.count { it.observed > 0 }), style = text.titleMedium)
        if (slots.all { it == null }) {
            Text(stringResource(R.string.daily_agp_empty))
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                profile.intervals.keys.forEach { length ->
                    FilterChip(selected = step == length, onClick = { step = length },
                        label = { Text(stringResource(R.string.daily_agp_step, length)) })
                }
            }
            Text(stringResource(R.string.daily_agp_legend, units.unitLabel), style = text.bodyMedium)
            val ceiling = graphCeiling(slots.mapNotNull { it?.upper })
            val summary = stringResource(R.string.daily_agp_accessible, slots.count { it != null }, slots.size)
            ChartFrame(vm, ceiling, listOf("00", "06", "12", "18", "24")) {
                Canvas(Modifier.fillMaxSize().semantics { contentDescription = summary }
                    .pointerInput(slots) {
                        detectTapGestures { point ->
                            minute = (point.x / size.width * slots.size).toInt().coerceIn(slots.indices) * step
                        }
                    }) {
                    val width = size.width / slots.size
                    fun y(v: Double) = size.height * (1f - (v / ceiling).toFloat())
                    drawRect(colors.primary.copy(alpha = 0.12f), Offset(index * width, 0f), Size(width, size.height))
                    slots.forEachIndexed { i, band ->
                        if (band != null) {
                            val x = i * width
                            drawRect(colors.primary.copy(alpha = 0.24f), Offset(x, y(band.upper)),
                                Size(width, y(band.lower) - y(band.upper)))
                            drawLine(colors.primary, Offset(x, y(band.middle)), Offset(x + width, y(band.middle)), 3.dp.toPx())
                            if (band.imported > 0) drawCircle(colors.tertiary, 2.dp.toPx(), Offset(x + width / 2, size.height - 4.dp.toPx()))
                        }
                    }
                    val x = (index + 0.5f) * width
                    drawLine(colors.onSurface, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                }
            }
            Surface(color = colors.secondaryContainer, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { minute = (index - 1) * step }, enabled = index > 0, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.review_older))
                        }
                        fun clock(m: Int) = "%02d:%02d".format(m / 60, m % 60)
                        Text(clock(index * step) + "–" + clock((index + 1) * step), style = text.titleSmall, modifier = Modifier.weight(1.3f))
                        TextButton(onClick = { minute = (index + 1) * step }, enabled = index < slots.lastIndex, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.review_newer))
                        }
                    }
                    if (current == null) Text(stringResource(R.string.review_missing))
                    else {
                        Text(stringResource(R.string.daily_agp_median, units.fromMgdlToStringInUnits(current.middle), units.unitLabel), style = text.titleLarge)
                        Text(stringResource(R.string.daily_agp_quartiles, units.fromMgdlToStringInUnits(current.lower),
                            units.fromMgdlToStringInUnits(current.upper), current.days))
                        if (current.imported > 0) Text(stringResource(R.string.history_lumi_count, current.imported))
                    }
                }
            }
        }
        Text(stringResource(R.string.daily_agp_method), style = text.bodyMedium, color = colors.onSurfaceVariant)
        var details by rememberSaveable { mutableStateOf(false) }
        TextButton(onClick = { details = !details }) {
            Text(stringResource(if (details) R.string.daily_agp_hide else R.string.daily_agp_coverage))
        }
        if (details) {
            Text(stringResource(R.string.daily_agp_coverage_note), style = text.bodyMedium)
            days.forEach { day ->
                Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(formatter.format(day.day), style = text.labelLarge)
                    LinearProgressIndicator(progress = { day.observed.toFloat() / day.possible.coerceAtLeast(1) }, modifier = Modifier.weight(1f))
                    Text(stringResource(R.string.review_index, day.observed, day.possible), style = text.labelLarge)
                    if (day.imported > 0) Text(stringResource(R.string.history_lumi_short, day.imported), style = text.labelMedium)
                }
            }
        }
    }
}

internal fun graphCeiling(values: List<Double>) = kotlin.math.ceil((values.maxOrNull() ?: 180.0).coerceAtLeast(180.0) / 90.0) * 90.0

@Composable
internal fun ChartFrame(vm: StatsViewModel, ceiling: Double, ticks: List<String>, chart: @Composable () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.labelMedium
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.height(164.dp), verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
            listOf(ceiling, ceiling / 2).forEach { Text(vm.profileUtil.fromMgdlToStringInUnits(it), style = style, color = ink) }
            Text("0", style = style, color = ink)
        }
        Column(Modifier.weight(1f)) {
            Box(Modifier.fillMaxWidth().height(164.dp).padding(vertical = 8.dp)) {
                Canvas(Modifier.fillMaxSize()) {
                    for (n in 0..2) {
                        val y = size.height * n / 2
                        drawLine(ink.copy(alpha = 0.28f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                    }
                }
                chart()
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                ticks.forEach { Text(it, style = style, color = ink) }
            }
        }
    }
}
