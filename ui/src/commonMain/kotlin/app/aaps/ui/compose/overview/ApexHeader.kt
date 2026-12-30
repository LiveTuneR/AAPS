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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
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
import app.aaps.ui.compose.overview.chips.CobUiState
import app.aaps.ui.compose.overview.chips.carbsLaterText
import app.aaps.ui.compose.overview.chips.carbsRequiredText
import app.aaps.ui.compose.overview.chips.slowAbsorptionText
import app.aaps.ui.compose.overview.chips.spokenText
import app.aaps.ui.compose.overview.graphs.BgInfoUiState
import app.aaps.ui.compose.overview.graphs.GraphViewModel

/** In 4.0.2 the plain COB number no longer contains these notices. Keep them outside
 * the fixed tiles, where they are visible even when details are collapsed. */
@Composable
internal fun ApexCarbNotices(cob: CobUiState) {
    carbsRequiredText(cob.carbsReq)?.let {
        Text(it, Modifier.testTag("apex-carbs-required"), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
    }
    carbsLaterText(cob.futureCarbs)?.let {
        Text(it, Modifier.testTag("apex-carbs-later"), style = MaterialTheme.typography.bodyMedium)
    }
    slowAbsorptionText(cob.slowAbsorption)?.let {
        Text(it, Modifier.testTag("apex-carbs-slow"), style = MaterialTheme.typography.bodyMedium)
    }
}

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
    val colors = apexPalette()
    val green = colors.green
    val cyan = colors.cyan
    val amber = colors.amber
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

    val frame = RoundedCornerShape(20.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("apex-header").clip(frame)
        .background(Brush.linearGradient(listOf(colors.raised, colors.panel, colors.panel)))
        .border(0.7.dp, colors.outline.copy(alpha = 0.62f), frame)
        .padding(horizontal = 8.dp, vertical = 9.dp)) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        // Reflow instead of shrinking the numbers or clipping the extra line on a large font.
        val wide = maxWidth >= 316.dp * scale
        val diameter = if (wide) (maxWidth * 0.366f).coerceAtMost(156.dp * scale) else (133.dp * scale).coerceAtMost(maxWidth)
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

    bg.bgInfo?.sensor?.let { sensor ->
        val clock = LocalDateUtil.current
        val sample = clock.timeString(sensor.sampleAt)
        val grid = sensor.gridAt
        val text = if (grid != null && sensor.gridText != null)
            stringResource(UiStrings.apex9_sensor_grid, sample, sensor.gridText.orEmpty(), units, clock.timeString(grid))
        else stringResource(UiStrings.apex9_sensor_wait, sample)
        Text(text, Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp).testTag("apex-cgm-grid"),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
    }

    ApexCarbNotices(cob)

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
                            if (reading.sensor != null) Text(stringResource(UiStrings.apex9_sensor_note))
                            HeaderLine(stringResource(UiStrings.apex8_header_short_delta), reading.shortAvgDeltaText ?: unknown)
                            HeaderLine(stringResource(UiStrings.apex8_header_long_delta), reading.longAvgDeltaText ?: unknown)
                        }
                        CgmAppButton()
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
                        Text(cob.spokenText().ifBlank { unknown })
                        info.mealTiming?.let { times ->
                            HeaderLine(stringResource(UiStrings.apex9_input_cgm), date.dateAndTimeString(times.cgmAt))
                            HeaderLine(stringResource(UiStrings.apex9_input_cob), date.dateAndTimeString(times.cobAt))
                            if (times.differenceMs >= 60_000L)
                                Text(stringResource(UiStrings.apex9_input_age_difference, times.differenceMs / 1000L), style = MaterialTheme.typography.bodyMedium)
                        }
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
                        if (bg.bgInfo?.isOutdated == false) {
                            info.forecast?.takeIf { it.sampleAt in (now - 420_000L)..now && it.calculatedAt <= now }
                                ?.let { ForecastDetails(it) }
                        }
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
    val shape = RoundedCornerShape(11.dp)
    val colors = apexPalette()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        entries.chunked(columns).forEach { pair ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                pair.forEach { tile ->
                    val fill = remember(tile.tint, colors) {
                        Brush.linearGradient(listOf(
                            lerp(colors.panel, tile.tint, if (colors.dark) 0.115f else 0.09f),
                            lerp(colors.panel, tile.tint, if (colors.dark) 0.046f else 0.035f)
                        ))
                    }
                    Column(
                        Modifier.weight(1f).fillMaxHeight().heightIn(min = 46.dp)
                            .testTag("apex-header-" + tile.key).clip(shape).background(fill)
                            .border(0.6.dp, tile.tint.copy(alpha = 0.20f), shape)
                            .then(if (tile.action == null) Modifier.semantics(mergeDescendants = true) {} else Modifier.clickable(role = Role.Button, onClick = tile.action))
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.Center
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(tile.icon, null, Modifier.size(14.dp), tint = tile.tint)
                            Text(tile.title, color = tile.tint, style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold, letterSpacing = 0.15.sp)
                        }
                        Text(
                            buildAnnotatedString {
                                append(tile.text?.takeIf { it.isNotBlank() } ?: unknown)
                                tile.suffix?.let {
                                    withStyle(SpanStyle(fontSize = 10.sp, fontWeight = FontWeight.Normal, color = colors.muted)) { append(" " + it) }
                                }
                            },
                            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 18.sp, letterSpacing = (-0.15).sp, color = colors.text
                        )
                        tile.note?.let { Text(it, color = colors.muted, style = MaterialTheme.typography.labelSmall, lineHeight = 12.sp, letterSpacing = 0.sp) }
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
    val palette = apexPalette()
    // Preserve the selected clinical hue and improve legibility against the light surface.
    val ink = if (!palette.dark && color.luminance() > 0.18f) lerp(color, Color.Black, 0.54f) else color
    val age = if (invalid) stringResource(UiStrings.apex8_header_check_time) else state.timeAgoText
    val spoken = if (reading == null) stringResource(UiStrings.apex8_no_glucose)
    else bgSpokenDescription(reading.bgText + " " + units, reading.bgRange, reading.trendDescription, reading.deltaText, age, stale)
    Box(
        Modifier.size(diameter).testTag("apex-header-glucose").clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = spoken },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 3.dp.toPx()
            val radius = size.minDimension / 2f - stroke
            val rim = ink.copy(alpha = if (stale) 0.30f else 0.72f)
            drawCircle(Brush.radialGradient(listOf(palette.panel, ink.copy(alpha = 0.07f)), radius = radius), radius = radius)
            drawCircle(ink.copy(alpha = 0.08f), radius = radius - stroke, style = Stroke(stroke * 3f))
            drawCircle(Brush.linearGradient(listOf(rim, rim.copy(alpha = 0.24f), rim)), radius = radius, style = Stroke(stroke))
            drawCircle(rim.copy(alpha = 0.15f), radius = radius - 5.dp.toPx(), style = Stroke(0.7.dp.toPx()))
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
                    style = TextStyle(color = ink, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp, fontFeatureSettings = "tnum", textAlign = TextAlign.Center,
                        textDecoration = if (stale) TextDecoration.LineThrough else null),
                    autoSize = TextAutoSize.StepBased(20.sp, 40.sp, 1.sp)
                )
                Text(units, color = palette.muted, style = MaterialTheme.typography.labelMedium, lineHeight = 14.sp, letterSpacing = 0.sp)
                Row(Modifier.padding(vertical = 2.dp).background(ink.copy(alpha = 0.10f), RoundedCornerShape(12.dp)).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    reading.trendArrow?.let { Icon(it.directionToIcon(), null, Modifier.size(18.dp)) }
                    Text(if (reading.sensor != null) "CGM" else reading.deltaText ?: "—", color = palette.text, style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Ltr))
                }
                BasicText(
                    age, Modifier.fillMaxWidth(0.64f), maxLines = 1,
                    style = TextStyle(color = if (stale) MaterialTheme.colorScheme.error else palette.muted, textAlign = TextAlign.Center),
                    autoSize = TextAutoSize.StepBased(9.sp, 11.sp, 0.5.sp)
                )
            }
        }
    }
}
