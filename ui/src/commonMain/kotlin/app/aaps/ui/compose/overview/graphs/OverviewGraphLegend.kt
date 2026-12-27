package app.aaps.ui.compose.overview.graphs

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.LocalAapsScale
import app.aaps.core.ui.compose.LocalDecimalFormatter
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings
import app.aaps.ui.compose.overview.overviewRateAt

/** Every plot, including the treatment belt, reserves exactly the same width. */
@Composable
internal fun overviewLegendWidth(enabled: Boolean): Dp {
    val scale = LocalDensity.current.fontScale * LocalAapsScale.current
    // At very large text sizes keep the full chart and its accessible descriptions.
    return if (enabled && scale <= 1.4f) 76.dp * scale.coerceAtLeast(1f) else 0.dp
}

@Composable
internal fun OverviewGraphRow(width: Dp, tag: String, legend: @Composable () -> Unit, content: @Composable () -> Unit) {
    if (width == 0.dp) {
        content()
        return
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { content() }
        Column(Modifier.width(width).testTag(tag).padding(start = 5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            legend()
        }
    }
}

@Composable
internal fun OverviewLegendItem(label: String, value: String?, color: Color) {
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.size(6.dp).background(color, CircleShape))
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!value.isNullOrBlank()) {
            Text(value, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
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
    OverviewLegendItem(stringResource(UiStrings.apex8_bg_short), shown?.bgText, color.originalBgValue)
    val atReading = shown?.let { overviewRateAt(basal.actualBasal, it.timestamp) }
    if (atReading != null) {
        OverviewLegendItem(stringResource(CoreUiStrings.basal), stringResource(CoreUiStrings.pump_base_basal_rate, atReading), AapsTheme.elementColors.insulin)
    }
    if (forecast) OverviewLegendItem(stringResource(UiStrings.apex8_forecast), null, color.iobPrediction)
    if (target.isNotBlank()) OverviewLegendItem(stringResource(UiStrings.apex8_target), target, AapsTheme.elementColors.tempTarget)
    if (limits.lowMark.isFinite() && limits.highMark.isFinite() && limits.highMark > limits.lowMark) {
        OverviewLegendItem(stringResource(UiStrings.apex8_range), number(limits.lowMark) + "–" + number(limits.highMark), color.graphBgInRange)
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
    val colors = MaterialTheme.colorScheme
    val toolsLabel = stringResource(if (toolsOpen) UiStrings.apex8_close_tools else UiStrings.apex8_open_tools)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val buttonSize = 48.dp * scale.coerceAtMost(1.4f)
        val wrap = maxWidth < 116.dp * scale + buttonSize * 4
        val title: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(UiStrings.apex8_glucose), style = MaterialTheme.typography.titleSmall)
                if (onTools != null) {
                    Icon(if (toolsOpen) Icons.Default.ExpandLess else Icons.Default.Tune, null, Modifier.size(18.dp), tint = colors.primary)
                }
            }
        }
        val controls: @Composable (Modifier) -> Unit = { modifier ->
            if (onTools == null) Box(modifier, contentAlignment = Alignment.CenterStart) { title() }
            else Surface(
                onClick = onTools, shape = MaterialTheme.shapes.small,
                modifier = modifier.heightIn(min = 48.dp).testTag("apex-graph-tools").semantics { contentDescription = toolsLabel },
                color = if (toolsOpen) colors.secondaryContainer else Color.Transparent
            ) { Box(Modifier.padding(start = 4.dp), contentAlignment = Alignment.CenterStart) { title() } }
        }
        val ranges: @Composable () -> Unit = {
            Row(Modifier.selectableGroup()) {
                for (n in listOf(3, 6, 12, 24)) {
                    val current = n == hours
                    Box(
                        Modifier.width(buttonSize).heightIn(min = 48.dp).testTag("apex-range-$n")
                            .selectable(selected = current, role = Role.Tab, onClick = { onSelect(n) }),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (current) colors.secondaryContainer else Color.Transparent,
                            contentColor = if (current) colors.onSecondaryContainer else colors.onSurfaceVariant
                        ) {
                            Text(stringResource(UiStrings.apex8_hours_short, n),
                                Modifier.padding(horizontal = 6.dp, vertical = 7.dp), style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (current) FontWeight.Bold else FontWeight.Medium)
                        }
                    }
                }
            }
        }
        if (wrap) Column { controls(Modifier.fillMaxWidth()); ranges() }
        else Row(verticalAlignment = Alignment.CenterVertically) { controls(Modifier.weight(1f)); ranges() }
    }
}
