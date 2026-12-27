package app.aaps.ui.compose.overview

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.overview.graph.BgInfoData
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.core.interfaces.overview.graph.BolusType
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.core.ui.compose.stringResource
import app.aaps.core.ui.extensions.directionToIcon
import app.aaps.ui.UiStrings
import app.aaps.ui.compose.components.bgSpokenDescription
import app.aaps.ui.compose.main.TempTargetChipState
import app.aaps.ui.compose.overview.chips.ChipsViewModel
import app.aaps.ui.compose.overview.graphs.BgInfoUiState
import app.aaps.ui.compose.overview.graphs.GraphViewModel

/** Compact portrait layout. Keeps chip text intact, including required carbs and time on a temporary target. */
@Composable
internal fun ApexHeader(
    graph: GraphViewModel,
    chips: ChipsViewModel,
    target: String,
    targetState: TempTargetChipState,
    info: ApexOverviewInfo,
    onTarget: (() -> Unit)?,
    onIob: () -> Unit,
    onMenu: (() -> Unit)?,
    calcProgress: Int
) {
    val bg by graph.bgInfoState.collectAsStateWithLifecycle()
    val iob by chips.iobUiState.collectAsStateWithLifecycle()
    val cob by chips.cobUiState.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val green = if (dark) Color(0xFF32E96C) else Color(0xFF006E36)
    val cyan = if (dark) Color(0xFF6DD9ED) else Color(0xFF00687A)
    val amber = if (dark) Color(0xFFFFBB68) else Color(0xFF8C4B00)
    val insulinUnit = stringResource(CoreUiStrings.insulin_unit_shortname)
    val units = LocalProfileUtil.current.units.displayLabel
    val unknown = stringResource(CoreUiStrings.value_unavailable_short)
    // The source already validates the decision age and profile before using the chip as a fallback.
    val current = info.isfCurrent?.takeIf { it.isNotBlank() } ?: unknown
    val base = info.isfBase.orEmpty()
    val targetLabel = stringResource(when (targetState) {
        TempTargetChipState.None -> UiStrings.apex8_target
        TempTargetChipState.Active -> UiStrings.apex8_header_temp
        TempTargetChipState.Adjusted -> UiStrings.apex8_header_adjusted
    })
    val requested = stringResource(UiStrings.apex8_header_requested)
    val smbAmount = info.smbRequestedValue?.takeIf { it.isNotBlank() }
    val tiles = listOf(
        HeaderTile("target", Icons.Default.MyLocation, if (targetState == TempTargetChipState.Active) amber else green,
            targetLabel, target, action = onTarget),
        HeaderTile("iob", Icons.Default.WaterDrop, cyan, stringResource(UiStrings.apex8_iob_short), iob.text, action = onIob),
        HeaderTile("cob", Icons.Default.Restaurant, amber, stringResource(UiStrings.apex8_cob_short), cob.text) { selected = "cob" },
        HeaderTile("isf", Icons.Default.Functions, cyan, stringResource(UiStrings.apex8_isf_short), current,
            note = "$units/$insulinUnit",
            suffix = base.takeIf { it.isNotBlank() }?.let { stringResource(UiStrings.apex8_header_base, it) }) { selected = "isf" },
        HeaderTile("cr", Icons.Default.Grain, amber, "CR", info.cr) { selected = "cr" },
        HeaderTile("smb", Icons.Default.BarChart, cyan, "SMB", smbAmount ?: info.smbRequested,
            note = if (smbAmount == null) requested else stringResource(UiStrings.apex8_header_requested_unit, info.smbRequestedUnit ?: insulinUnit)
        ) { selected = "smb" }
    )

    BoxWithConstraints(Modifier.fillMaxWidth().testTag("apex-header")) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        // Reflow instead of shrinking the numbers or clipping the extra line on a large font.
        val wide = maxWidth >= 326.dp * scale
        val diameter = if (wide) (maxWidth * 0.357f).coerceAtMost(156.dp * scale) else (133.dp * scale).coerceAtMost(maxWidth)
        val circle: @Composable () -> Unit = {
            HeaderGlucose(bg, diameter, calcProgress) { selected = "glucose" }
        }
        if (wide) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                circle()
                HeaderTiles(tiles, 2, unknown, Modifier.weight(1f))
            }
        } else {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                circle()
                HeaderTiles(tiles, if (this@BoxWithConstraints.maxWidth >= 222.dp * scale) 2 else 1, unknown, Modifier.fillMaxWidth())
            }
        }
        if (onMenu != null) CompactMenuButton(onMenu, Modifier.align(Alignment.TopStart))
    }

    val detail = selected ?: return
    val date = LocalDateUtil.current
    val now = date.now()
    val title = when (detail) {
        "glucose" -> stringResource(CoreUiStrings.glucose)
        "cob" -> stringResource(UiStrings.apex8_cob)
        "isf" -> stringResource(UiStrings.apex8_sensitivity)
        "cr" -> stringResource(UiStrings.apex8_header_cr)
        else -> "SMB"
    }
    AlertDialog(
        onDismissRequest = { selected = null },
        title = { Text(title) },
        confirmButton = { TextButton(onClick = { selected = null }) { Text(stringResource(CoreUiStrings.close)) } },
        text = {
            Column(Modifier.testTag("apex-header-detail").verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (detail) {
                    "glucose" -> {
                        val reading = bg.bgInfo
                        if (reading == null) Text(stringResource(UiStrings.apex8_no_glucose))
                        else {
                            if (reading.timestamp !in 1..now) Text(stringResource(UiStrings.apex8_invalid_time), color = MaterialTheme.colorScheme.error)
                            else if (reading.headerStale(now)) Text(stringResource(UiStrings.apex8_old_reading), color = MaterialTheme.colorScheme.error)
                            Text(reading.bgText + " " + units + " · " + date.dateAndTimeString(reading.timestamp))
                            Text(reading.trendDescription + " " + reading.deltaText.orEmpty())
                            HeaderLine(stringResource(UiStrings.apex8_header_short_delta), reading.shortAvgDeltaText ?: unknown)
                            HeaderLine(stringResource(UiStrings.apex8_header_long_delta), reading.longAvgDeltaText ?: unknown)
                        }
                    }
                    "isf", "cr" -> {
                        HeaderLine(stringResource(UiStrings.apex8_isf_display), "$current $units/$insulinUnit")
                        HeaderLine(stringResource(UiStrings.apex8_isf_profile), base.ifBlank { unknown } + " " + units + "/" + insulinUnit)
                        HeaderLine(stringResource(UiStrings.apex8_header_cr), (info.cr ?: unknown) + " " + stringResource(UiStrings.apex8_header_cr_units, insulinUnit))
                        info.decisionAt?.let {
                            HeaderLine(stringResource(UiStrings.apex8_header_calculation), date.dateAndTimeString(it))
                            val sensitivity by chips.sensitivityUiState.collectAsStateWithLifecycle()
                            if (sensitivity.dialogText.isNotBlank()) Text(sensitivity.dialogText)
                        }
                    }
                    "cob" -> {
                        val treatment by graph.treatmentGraphFlow.collectAsStateWithLifecycle()
                        val last = treatment.carbs.filter { it.isValid && it.timestamp in 1..now }.maxByOrNull { it.timestamp }
                        Text(cob.text.ifBlank { unknown })
                        HeaderLine(stringResource(UiStrings.apex8_last_carbs), last?.let { date.dateAndTimeString(it.timestamp) + " · " + it.label } ?: unknown)
                        Text(stringResource(UiStrings.apex8_carbs_note))
                    }
                    "smb" -> {
                        val treatment by graph.treatmentGraphFlow.collectAsStateWithLifecycle()
                        val last = treatment.boluses.filter { it.isValid && it.bolusType == BolusType.SMB && it.timestamp in 1..now }.maxByOrNull { it.timestamp }
                        HeaderLine(requested, info.smbRequested ?: unknown)
                        info.decisionAt?.let { HeaderLine(stringResource(UiStrings.apex8_header_calculation), date.dateAndTimeString(it)) }
                        HeaderLine(stringResource(UiStrings.apex8_last_smb), last?.let { date.dateAndTimeString(it.timestamp) + " · " + it.label } ?: unknown)
                        Text(stringResource(UiStrings.apex8_header_smb_note))
                    }
                }
            }
        }
    )
}

@Composable
private fun HeaderLine(label: String, value: String) {
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

private data class HeaderTile(
    val key: String,
    val icon: ImageVector,
    val tint: Color,
    val title: String,
    val text: String?,
    val note: String? = null,
    val suffix: String? = null,
    val action: (() -> Unit)?
)

@Composable
private fun HeaderTiles(entries: List<HeaderTile>, columns: Int, unknown: String, modifier: Modifier) {
    val shape = RoundedCornerShape(6.dp)
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        entries.chunked(columns).forEach { pair ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                pair.forEach { tile ->
                    Row(
                        Modifier.weight(1f).fillMaxHeight().heightIn(min = 44.dp)
                            .testTag("apex-header-" + tile.key).clip(shape)
                            .background(tile.tint.copy(alpha = 0.08f)).border(0.7.dp, tile.tint.copy(alpha = 0.4f), shape)
                            .then(if (tile.action == null) Modifier.semantics(mergeDescendants = true) {} else Modifier.clickable(role = Role.Button, onClick = tile.action))
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(tile.icon, null, Modifier.size(16.dp), tint = tile.tint)
                        Column(Modifier.weight(1f)) {
                            Text(tile.title, color = secondary, fontSize = 10.sp, lineHeight = 12.sp, letterSpacing = 0.2.sp)
                            Text(
                                buildAnnotatedString {
                                    append(tile.text?.takeIf { it.isNotBlank() } ?: unknown)
                                    tile.suffix?.let {
                                        withStyle(SpanStyle(fontSize = 9.sp, fontWeight = FontWeight.Normal, color = secondary)) { append(" " + it) }
                                    }
                                },
                                fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 15.sp, letterSpacing = 0.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            tile.note?.let { Text(it, color = secondary, fontSize = 9.sp, lineHeight = 11.sp, letterSpacing = 0.sp) }
                        }
                    }
                }
            }
        }
    }
}

// The graph updates the displayed age even when no new reading refreshes the cached flag.
internal fun BgInfoData.headerStale(now: Long): Boolean =
    isOutdated || timestamp !in 1..now || timestamp < now - T.mins(Constants.OLD_BG_MINUTES).msecs()

@Composable
private fun HeaderGlucose(state: BgInfoUiState, diameter: Dp, progress: Int, onClick: () -> Unit) {
    val reading = state.bgInfo
    val units = LocalProfileUtil.current.units.displayLabel
    val now = LocalDateUtil.current.now()
    val invalid = reading != null && reading.timestamp !in 1..now
    val stale = reading?.headerStale(now) == true
    val neutral = MaterialTheme.colorScheme.onSurfaceVariant
    val color = when {
        stale || reading == null -> neutral
        reading.bgRange == BgRange.HIGH -> AapsTheme.generalColors.bgHigh
        reading.bgRange == BgRange.LOW -> AapsTheme.generalColors.bgLow
        else -> AapsTheme.generalColors.bgInRange
    }
    val age = if (invalid) stringResource(UiStrings.apex8_header_check_time) else state.timeAgoText
    val spoken = if (reading == null) stringResource(UiStrings.apex8_no_glucose)
    else bgSpokenDescription(reading.bgText + " " + units, reading.bgRange, reading.trendDescription, reading.deltaText, age, stale)
    Box(
        Modifier.size(diameter).testTag("apex-header-glucose").clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = spoken },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 5.5.dp.toPx()
            drawCircle(color.copy(alpha = 0.53f), radius = (size.minDimension - stroke) / 2f, style = Stroke(stroke))
        }
        if (progress in 1..99) {
            Canvas(Modifier.fillMaxSize().padding(8.dp)) {
                drawArc(neutral, -90f, progress * 3.6f, useCenter = false, style = Stroke(2.dp.toPx()))
            }
        }
        if (reading == null) {
            Text(spoken, Modifier.fillMaxWidth(0.75f), textAlign = TextAlign.Center, fontSize = 13.sp, lineHeight = 16.sp)
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText(
                    reading.bgText, Modifier.fillMaxWidth(0.73f), maxLines = 1,
                    style = TextStyle(color = color, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                        textDecoration = if (stale) TextDecoration.LineThrough else null),
                    autoSize = TextAutoSize.StepBased(20.sp, 38.sp, 1.sp)
                )
                Text(units, fontSize = 12.sp, lineHeight = 15.sp, letterSpacing = 0.sp)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    reading.trendArrow?.let { Icon(it.directionToIcon(), null, Modifier.size(18.dp)) }
                    Text(reading.deltaText ?: "—", style = TextStyle(textDirection = TextDirection.Ltr, fontSize = 15.sp, lineHeight = 20.sp))
                }
                BasicText(
                    age, Modifier.fillMaxWidth(0.64f), maxLines = 1,
                    style = TextStyle(color = if (stale) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center),
                    autoSize = TextAutoSize.StepBased(8.sp, 10.5.sp, 0.5.sp)
                )
            }
        }
    }
}
