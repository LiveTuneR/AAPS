package app.aaps.ui.compose.overview.graphs

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.LocalAapsScale
import app.aaps.core.ui.compose.LocalDecimalFormatter
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings
import app.aaps.ui.compose.overview.apexPalette
import app.aaps.ui.compose.overview.overviewRateAt

/** Every plot, including the treatment belt, reserves exactly the same width. */
@Composable
internal fun overviewLegendWidth(enabled: Boolean): Dp {
    val scale = LocalDensity.current.fontScale * LocalAapsScale.current
    return if (enabled && scale <= 1.2f) 82.dp * scale.coerceAtLeast(1f) else 0.dp
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OverviewGraphRow(
    width: Dp,
    tag: String,
    enabled: Boolean,
    legend: @Composable () -> Unit,
    content: @Composable () -> Unit
) {
    if (!enabled) {
        content()
        return
    }
    if (width == 0.dp) {
        // At large font sizes the legend reflows under the plot, keeping all labels and values.
        Column(Modifier.fillMaxWidth()) {
            content()
            FlowRow(
                Modifier.fillMaxWidth().testTag(tag).padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) { legend() }
        }
        return
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { content() }
        Column(
            Modifier.width(width).testTag(tag).padding(start = 7.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) { legend() }
    }
}

internal enum class LegendMark { LINE, READING, DASH, BAND, STEP }

@Composable
internal fun OverviewLegendItem(label: String, value: String?, color: Color, mark: LegendMark = LegendMark.LINE) {
    val colors = apexPalette()
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(14.dp, 9.dp)) {
                fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(
                    color, Offset(x1 * size.width, y1 * size.height), Offset(x2 * size.width, y2 * size.height),
                    strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round
                )
                when (mark) {
                    LegendMark.LINE -> line(.08f, .5f, .92f, .5f)
                    LegendMark.READING -> {
                        line(.08f, .5f, .92f, .5f)
                        drawCircle(color, radius = 2.8.dp.toPx())
                    }
                    LegendMark.DASH -> {
                        line(.08f, .5f, .36f, .5f)
                        line(.64f, .5f, .92f, .5f)
                    }
                    LegendMark.BAND -> {
                        line(.08f, .25f, .92f, .25f)
                        line(.08f, .75f, .92f, .75f)
                    }
                    LegendMark.STEP -> {
                        line(.08f, .75f, .5f, .75f)
                        line(.5f, .75f, .5f, .25f)
                        line(.5f, .25f, .92f, .25f)
                    }
                }
            }
            Text(label, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium, color = colors.muted)
        }
        if (!value.isNullOrBlank()) {
            Text(value, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold, color = colors.text)
        }
    }
}

@Composable
internal fun GlucoseGraphLegend(graph: GraphViewModel, state: BgInfoUiState, forecast: Boolean, target: String = "") {
    val limits by graph.chartConfigFlow.collectAsStateWithLifecycle()
    val decimal = LocalDecimalFormatter.current
    val units = LocalProfileUtil.current.units
    fun number(value: Double) = if (units == GlucoseUnit.MGDL) decimal.to0Decimal(value) else decimal.to1Decimal(value)
    val color = AapsTheme.generalColors
    val basal by graph.basalGraphFlow.collectAsStateWithLifecycle()
    val shown = state.bgInfo?.takeUnless { it.isOutdated }
    OverviewLegendItem(stringResource(UiStrings.apex8_bg_short), shown?.bgText, color.originalBgValue, LegendMark.READING)
    val atReading = shown?.let { overviewRateAt(basal.actualBasal, it.timestamp) }
    if (atReading != null) {
        OverviewLegendItem(stringResource(CoreUiStrings.basal), stringResource(CoreUiStrings.pump_base_basal_rate, atReading), AapsTheme.elementColors.insulin, LegendMark.STEP)
    }
    if (forecast) OverviewLegendItem(stringResource(UiStrings.apex8_forecast), null, color.iobPrediction, LegendMark.DASH)
    if (target.isNotBlank()) OverviewLegendItem(stringResource(UiStrings.apex8_target), target, AapsTheme.elementColors.tempTarget)
    if (limits.lowMark.isFinite() && limits.highMark.isFinite() && limits.highMark > limits.lowMark) {
        OverviewLegendItem(stringResource(UiStrings.apex8_range), number(limits.lowMark) + "–" + number(limits.highMark), color.graphBgInRange, LegendMark.BAND)
    }
}

/** A shortcut for the standard Vico viewport. Manual zoom and pan remain available. */
@Composable
internal fun GraphRangeSelector(
    hours: Int,
    toolsOpen: Boolean,
    onTools: (() -> Unit)?,
    onSelect: (Int) -> Unit
) {
    val colors = apexPalette()
    val toolsLabel = stringResource(if (toolsOpen) UiStrings.apex8_close_tools else UiStrings.apex8_open_tools)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val stripWidth = 184.dp * scale
        val wrap = maxWidth < 116.dp * scale + stripWidth
        val columns = if (maxWidth < 144.dp * scale + 8.dp) 2 else 4
        val title: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(stringResource(UiStrings.apex8_glucose), fontSize = 15.sp, lineHeight = 19.sp,
                    fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp, color = colors.text)
                if (onTools != null) {
                    Icon(if (toolsOpen) Icons.Default.ExpandLess else Icons.Default.Tune, null, Modifier.size(17.dp), tint = colors.cyan)
                }
            }
        }
        val controls: @Composable (Modifier) -> Unit = { modifier ->
            if (onTools == null) Box(modifier.padding(start = 5.dp), contentAlignment = Alignment.CenterStart) { title() }
            else Surface(
                onClick = onTools, shape = RoundedCornerShape(12.dp),
                modifier = modifier.heightIn(min = 48.dp).testTag("apex-graph-tools").semantics { contentDescription = toolsLabel },
                color = if (toolsOpen) colors.raised else Color.Transparent
            ) { Box(Modifier.padding(start = 5.dp), contentAlignment = Alignment.CenterStart) { title() } }
        }
        val ranges: @Composable (Modifier) -> Unit = { modifier ->
            val shape = RoundedCornerShape(14.dp)
            Column(modifier.selectableGroup().background(colors.raised, shape).border(1.dp, colors.outline, shape).padding(3.dp)) {
                listOf(3, 6, 12, 24).chunked(columns).forEach { group ->
                    Row(Modifier.fillMaxWidth()) {
                        for (n in group) {
                            val current = n == hours
                            Box(
                                Modifier.weight(1f).heightIn(min = 44.dp).testTag("apex-range-$n")
                                    .clip(RoundedCornerShape(11.dp))
                                    .selectable(selected = current, role = Role.Tab, onClick = { onSelect(n) }),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    Modifier.fillMaxWidth().heightIn(min = 36.dp)
                                        .background(if (current) colors.cyan else Color.Transparent, RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(stringResource(UiStrings.apex8_hours_short, n),
                                        fontSize = 13.sp, lineHeight = 17.sp, letterSpacing = 0.sp,
                                        color = if (current) colors.panel else colors.muted,
                                        fontWeight = if (current) FontWeight.Bold else FontWeight.Medium)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (wrap) Column { controls(Modifier.fillMaxWidth()); ranges(Modifier.fillMaxWidth()) }
        else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            controls(Modifier.weight(1f))
            ranges(Modifier.width(stripWidth))
        }
    }
}
