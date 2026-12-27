package app.aaps.ui.compose.overview

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.statusLevelToDescription
import app.aaps.core.ui.compose.stringResource
import app.aaps.core.ui.compose.stringResourceOrNull
import app.aaps.ui.UiStrings
import app.aaps.ui.compose.overview.graphs.GraphViewModel
import app.aaps.ui.compose.overview.statusLights.StatusItem
import app.aaps.ui.compose.overview.statusLights.StatusViewModel

// The three contours from cb9c88a, shared across platforms on their original 32-unit grid.
private val devicePaths = listOf(
    listOf("M5,7H25V25H5Q3,25 3,23V9Q3,7 5,7ZM25,7H29V14H25M7,11H17V21H7ZM21,11V12M21,20V21" to 1.7f, "M8,18H10L12,14L14,17H16M23,16A2,2 0,1 0,19,16A2,2 0,1 0,23,16" to 1.5f),
    listOf("M23,12A9,9 0,1 0,5,12A9,9 0,1 0,23,12M18,12A4,4 0,1 0,10,12A4,4 0,1 0,18,12M14,16V25Q14,29 20,29H27M27,26V31" to 1.7f),
    listOf("M15,6C9,6 5,10 5,16C5,23 9,28 15,28C21,28 25,23 25,16M20,16C20,12 18,10 15,10C12,10 10,12 10,16C10,20 12,23 15,23C18,23 20,20 20,16M14,14H16V18H14ZM22,8Q26,9 26,13M24,4Q30,5 30,11" to 1.7f)
)

@Composable
private fun DeviceGlyph(index: Int, tint: Color) {
    val strokes = remember(index) { devicePaths[index].map { (path, width) ->
        PathParser().parsePathString(path).toPath() to Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)
    } }
    Canvas(Modifier.size(20.dp)) {
        scale(size.width / 32f, size.height / 32f, Offset.Zero) {
            strokes.forEach { (path, style) -> drawPath(path, tint, style = style) }
        }
    }
}

@Composable
internal fun apexElapsed(ms: Long): String {
    val minutes = ms / 60_000L
    return when {
        ms < 0L -> stringResource(CoreUiStrings.value_unavailable_short)
        minutes >= 1440 -> stringResource(UiStrings.apex_device_day_hour, minutes / 1440, minutes / 60 % 24)
        minutes >= 60 -> stringResource(UiStrings.apex_device_hours_minutes, minutes / 60, minutes % 60)
        minutes > 0 -> stringResource(UiStrings.apex_device_minutes, minutes)
        else -> stringResource(UiStrings.apex_device_seconds, ms / 1000)
    }
}

private data class DeviceSummary(
    val title: String, val value: String, val subtitle: String?, val color: Color,
    val warnings: List<String>, val critical: Boolean, val details: List<Pair<String, String?>>
)
private data class MiniStatus(
    val title: String, val value: String, val icon: ImageVector, val color: Color,
    val details: List<Pair<String, String?>>, val open: (() -> Unit)? = null
)

private fun StatusItem?.isCritical() =
    this?.ageStatus == StatusLevel.CRITICAL || this?.levelStatus == StatusLevel.CRITICAL

@Composable
private fun deviceWarnings(item: StatusItem?): List<String> {
    if (item == null) return emptyList()
    val age = stringResourceOrNull(statusLevelToDescription(item.ageStatus))
    val level = stringResourceOrNull(statusLevelToDescription(item.levelStatus))
    return listOfNotNull(
        age?.let { item.label + " · " + stringResource(UiStrings.apex_device_elapsed) + " · " + it },
        level?.let { item.label + " · " + it }
    )
}

@Composable
private fun StatusItem?.deviceAge(now: Long, unknown: String): String {
    val changed = this?.changedAt
    if (changed != null) return if (changed in 1..now) apexElapsed(now - changed) else unknown
    return this?.age?.takeIf { it.isNotBlank() && it != "-" } ?: unknown
}

@Composable
internal fun ApexDeviceRow(
    status: StatusViewModel,
    graph: GraphViewModel,
    sources: OverviewSources,
    mode: String,
    profile: String,
    basal: String,
    pumpActivity: String?,
    onProfile: (() -> Unit)? = null,
    onMode: (() -> Unit)? = null
) {
    val state by status.uiState.collectAsStateWithLifecycle()
    val bg by graph.bgInfoState.collectAsStateWithLifecycle()
    val tick by graph.nowTimestamp.collectAsStateWithLifecycle()
    val pumpTime = sources.pumpDataTime?.collectAsStateWithLifecycle()?.value
    val date = LocalDateUtil.current
    val now = remember(tick, bg.bgInfo?.timestamp, state, pumpTime) { date.now() }
    fun dateLabel(t: Long?) = t?.takeIf { it in 1..now }?.let { date.dateAndTimeString(it) }
    val info = sources.info
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.4f
    val cyan = if (dark) Color(0xff6ed6e7) else Color(0xff006773)
    val violet = if (dark) Color(0xffbe9de8) else Color(0xff70419e)
    val green = if (dark) Color(0xff3ce47b) else Color(0xff046a36)
    val amber = if (dark) Color(0xffffbd72) else Color(0xff834800)
    val unknown = stringResource(UiStrings.apex_device_unknown)
    val shortUnknown = stringResource(CoreUiStrings.value_unavailable_short)
    val link = stringResource(when (info.pumpConnected) {
        true -> UiStrings.apex_device_connected
        false -> UiStrings.apex_device_disconnected
        null -> UiStrings.apex_device_unknown
    })
    val site = state.cannulaStatus
    val sensor = state.sensorStatus
    val reservoir = state.insulinStatus
    val battery = state.batteryStatus
    val bgAt = bg.bgInfo?.timestamp?.takeIf { it in 1..now }
    val stale = bg.bgInfo?.isOutdated == true
    val pumpWarnings = deviceWarnings(reservoir) + deviceWarnings(battery) +
        listOfNotNull(link.takeIf { info.pumpConnected == false })
    val siteWarnings = deviceWarnings(site)
    val sensorWarnings = deviceWarnings(sensor) + listOfNotNull(
        sources.glucoseWarning?.takeIf { it.isNotBlank() },
        if (stale) stringResource(UiStrings.apex8_old_reading) else null
    )
    val pumpInfo = listOf(
        stringResource(UiStrings.apex8_pump) to sources.pump,
        stringResource(UiStrings.apex_device_connection) to link,
        stringResource(UiStrings.apex8_last_pump) to dateLabel(pumpTime),
        stringResource(UiStrings.apex8_reservoir) to reservoir?.level,
        stringResource(UiStrings.apex8_pump_activity) to pumpActivity
    ) + listOfNotNull(
        battery?.level?.let { stringResource(UiStrings.apex_device_charge) to it },
        reservoir?.changedAt?.let { stringResource(UiStrings.apex_device_fill_age) to reservoir.deviceAge(now, unknown) }
    )
    val devices = listOf(
        DeviceSummary(
            stringResource(UiStrings.apex_device_pump), link,
            listOfNotNull(reservoir?.level, battery?.level).joinToString(" / ").ifBlank { shortUnknown },
            cyan, pumpWarnings, info.pumpConnected == false || reservoir.isCritical() || battery.isCritical(), pumpInfo
        ),
        DeviceSummary(
            stringResource(UiStrings.apex_device_site), site.deviceAge(now, unknown),
            siteWarnings.firstOrNull()?.let { stringResource(UiStrings.apex_device_warning) },
            violet, siteWarnings, site.isCritical(), listOf(
                stringResource(UiStrings.apex_device_change) to dateLabel(site?.changedAt),
                stringResource(UiStrings.apex_device_elapsed) to site.deviceAge(now, unknown),
                stringResource(UiStrings.apex_device_consumption) to site?.level
            )
        ),
        DeviceSummary(
            stringResource(UiStrings.apex_device_sensor), sensor.deviceAge(now, unknown),
            if (stale) stringResource(UiStrings.apex_device_old)
            else stringResource(UiStrings.apex_device_bg, bgAt?.let { apexElapsed(now - it) } ?: shortUnknown),
            green, sensorWarnings, stale || sensor.isCritical() || !sources.glucoseWarning.isNullOrBlank(), listOf(
                stringResource(UiStrings.apex_device_source) to sources.glucose,
                stringResource(UiStrings.apex_device_change) to dateLabel(sensor?.changedAt),
                stringResource(UiStrings.apex_device_recorded) to dateLabel(bgAt),
                stringResource(UiStrings.apex8_sensor_battery) to sensor?.level
            )
        )
    )
    val smb = when (info.smbStatus) {
        "ON" -> stringResource(UiStrings.apex_device_on) to green
        "OFF" -> stringResource(UiStrings.apex_device_off) to scheme.error
        "WAIT" -> stringResource(UiStrings.apex_device_wait) to amber
        "BLOCKED" -> stringResource(UiStrings.apex_device_blocked) to scheme.error
        else -> shortUnknown to scheme.onSurfaceVariant
    }
    val mini = listOf(
        MiniStatus(stringResource(UiStrings.apex_device_smb), smb.first, Icons.Default.Bolt, smb.second, listOf(
            stringResource(UiStrings.apex_device_status) to smb.first.takeUnless { info.smbStatus == null },
            stringResource(UiStrings.apex_device_requested) to info.smbRequested,
            stringResource(UiStrings.apex_device_decision_at) to dateLabel(info.decisionAt),
            stringResource(UiStrings.apex8_algorithm) to sources.algorithm
        )),
        MiniStatus(stringResource(UiStrings.apex_device_loop), info.loopAgo ?: shortUnknown, Icons.Default.Sync, cyan, listOf(
            stringResource(UiStrings.apex_device_timing_hint) to info.loopAgo,
            stringResource(UiStrings.apex8_mode) to mode,
            stringResource(UiStrings.apex8_algorithm) to sources.algorithm
        ), onMode),
        MiniStatus(stringResource(UiStrings.apex_device_sync), info.syncAgo ?: shortUnknown, Icons.Default.CloudQueue,
            if (info.pumpConnected == false) scheme.error else cyan, listOf(
                stringResource(UiStrings.apex_device_sync_detail) to info.syncAgo
            ) + pumpInfo),
        MiniStatus(stringResource(UiStrings.apex_device_profile), info.profilePercent ?: shortUnknown, Icons.Default.Person, violet, listOf(
            stringResource(UiStrings.apex_device_profile_title) to profile,
            stringResource(UiStrings.apex_device_profile) to info.profilePercent,
            stringResource(UiStrings.apex8_basal) to basal
        ), onProfile)
    )
    var selected by rememberSaveable { mutableIntStateOf(-1) }
    fun toggle(index: Int) { selected = if (selected == index) -1 else index }
    val showDetails = stringResource(UiStrings.apex_device_card_detail)
    val scale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = maxWidth.value / scale
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val perRow = if (width < 255) 1 else 3
            devices.chunked(perRow).forEachIndexed { row, entries ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    entries.forEachIndexed { col, item ->
                        val index = row * perRow + col
                        val active = selected == index
                        val accent = when {
                            item.critical -> scheme.error
                            item.warnings.isNotEmpty() -> amber
                            else -> item.color
                        }
                        val stateText = stringResource(if (active) UiStrings.apex8_expanded else UiStrings.apex8_collapsed)
                        Surface(
                            modifier = Modifier.weight(1f).fillMaxHeight().testTag("apex-device-$index")
                                .semantics { stateDescription = stateText }
                                .clickable(onClickLabel = showDetails, role = Role.Button) { toggle(index) },
                            color = if (active) scheme.surfaceContainerHigh else scheme.surfaceContainer,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, accent.copy(alpha = if (active || item.warnings.isNotEmpty()) 0.88f else 0.34f))
                        ) {
                            Column(Modifier.heightIn(min = 70.dp).padding(horizontal = 6.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    DeviceGlyph(index, item.color)
                                    Text(item.title, Modifier.weight(1f), fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold)
                                    if (item.warnings.isNotEmpty()) {
                                        Icon(Icons.Default.Warning, item.warnings.joinToString(". "), Modifier.size(13.dp), tint = accent)
                                    }
                                }
                                Text(item.value, color = if (item.warnings.isEmpty()) scheme.onSurface else accent,
                                    fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold)
                                item.subtitle?.let { Text(it, color = scheme.onSurfaceVariant, fontSize = 11.sp, lineHeight = 14.sp) }
                            }
                        }
                    }
                }
            }

            val cols = if (width < 320) 2 else 4
            mini.chunked(cols).forEachIndexed { row, entries ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
                    entries.forEachIndexed { col, item ->
                        val index = 3 + row * cols + col
                        Row(
                            Modifier.weight(if (index == 6) 1.24f else 1f).fillMaxHeight().heightIn(min = 48.dp)
                                .testTag("apex-mini-$index")
                                .combinedClickable(role = Role.Button, onLongClickLabel = showDetails,
                                    onLongClick = { toggle(index) },
                                    onClick = { item.open?.invoke() ?: toggle(index) }),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally)
                        ) {
                            Icon(item.icon, null, Modifier.size(13.dp), tint = item.color)
                            Text(item.title + " " + item.value, color = item.color, fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp, lineHeight = 14.sp)
                        }
                    }
                }
            }

            if (selected in 0..6) {
                val device = devices.getOrNull(selected)
                val details = device?.details ?: mini[selected - 3].details
                val warnings = device?.warnings ?: if (selected == 5) pumpWarnings else emptyList()
                Surface(Modifier.fillMaxWidth().testTag("apex-device-detail-$selected"), shape = MaterialTheme.shapes.medium,
                    color = scheme.surfaceContainerHigh) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(device?.title ?: mini[selected - 3].title, style = MaterialTheme.typography.titleSmall)
                        warnings.distinct().forEach {
                            Text(it, color = if ((device ?: devices[0]).critical) scheme.error else amber,
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        details.forEach { (label, value) ->
                            Text(label + "  ·  " + (value?.takeIf { it.isNotBlank() && it != "-" } ?: unknown),
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        if (selected == 0 || selected == 5) {
                            Text(stringResource(UiStrings.apex_device_link_detail),
                                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                            PumpDiagnosticSummary(sources.info)
                        }
                        if (selected == 3) Text(stringResource(UiStrings.apex_device_smb_detail),
                            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
