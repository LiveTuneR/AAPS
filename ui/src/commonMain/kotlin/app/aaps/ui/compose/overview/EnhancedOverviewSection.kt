package app.aaps.ui.compose.overview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.overview.graph.BgDataPoint
import app.aaps.core.interfaces.overview.graph.BolusType
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.LocalAapsScale
import app.aaps.core.ui.compose.LocalConfig
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalDecimalFormatter
import app.aaps.core.ui.compose.LocalPreferences
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.core.ui.compose.icons.IcAs
import app.aaps.core.ui.compose.icons.IcCarbs
import app.aaps.core.ui.compose.icons.IcCgmInsert
import app.aaps.core.ui.compose.icons.IcPatchPump
import app.aaps.core.ui.compose.icons.IcPluginInsulin
import app.aaps.core.ui.compose.icons.IcTarget
import app.aaps.core.ui.compose.icons.Pump
import app.aaps.core.ui.compose.statusLevelToDescription
import app.aaps.core.ui.compose.stringResource
import app.aaps.core.ui.compose.stringResourceOrNull
import app.aaps.ui.UiStrings
import app.aaps.ui.compose.main.TempTargetChipState
import app.aaps.ui.compose.overview.chips.ChipsViewModel
import app.aaps.ui.compose.overview.graphs.GraphViewModel
import app.aaps.ui.compose.overview.statusLights.StatusViewModel

@Composable
internal fun rememberOverviewExpansion(): MutableState<Boolean> {
    val preferences = LocalPreferences.current
    return remember(preferences) { mutableStateOf(preferences.get(BooleanNonKey.OverviewEnhanced)) }
}

/** Read-only details within the existing scroll area. No commands, new timers or DB readers. */
@Composable
internal fun EnhancedOverviewSection(
    graphViewModel: GraphViewModel,
    chipsViewModel: ChipsViewModel,
    statusViewModel: StatusViewModel,
    sources: OverviewSources,
    profile: String,
    target: String,
    targetState: TempTargetChipState,
    mode: String,
    basalText: String,
    smbSetting: Boolean,
    pumpActivity: String?,
    expansion: MutableState<Boolean> = rememberOverviewExpansion(),
    toolsOnly: Boolean = false
) {
    val preferences = LocalPreferences.current
    var open by expansion
    val bg by graphViewModel.bgInfoState.collectAsStateWithLifecycle()
    val stale = bg.bgInfo?.isOutdated == true
    val summary = when {
        bg.bgInfo == null -> stringResource(UiStrings.apex8_no_glucose)
        stale -> stringResource(UiStrings.apex8_old_reading)
        !sources.glucoseWarning.isNullOrBlank() -> sources.glucoseWarning
        else -> sources.glucose
    }
    val state = stringResource(if (open) UiStrings.apex8_expanded else UiStrings.apex8_collapsed)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!toolsOnly) Surface(
            modifier = Modifier.fillMaxWidth().testTag("apex8-overview-toggle")
                .semantics { stateDescription = state }
                .clickable(role = Role.Button) {
                    val expanded = !open
                    preferences.put(BooleanNonKey.OverviewEnhanced, expanded)
                    open = expanded
                },
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = MaterialTheme.shapes.medium
        ) {
            Row(
                Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Dashboard, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(UiStrings.apex8_title), style = MaterialTheme.typography.titleSmall)
                    if (!summary.isNullOrBlank()) {
                        Text(summary, style = MaterialTheme.typography.bodySmall,
                            color = if (stale) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            }
        }
        if (!open) return@Column

        val readings by graphViewModel.bgReadingsFlow.collectAsStateWithLifecycle()
        val buckets by graphViewModel.bucketedDataFlow.collectAsStateWithLifecycle()
        val tick by graphViewModel.nowTimestamp.collectAsStateWithLifecycle()
        val date = LocalDateUtil.current
        // A sensor event can arrive between two ticks of the graph clock.
        val now = remember(tick, readings, buckets, bg.bgInfo?.timestamp) { date.now() }
        val timeline = remember(readings, buckets) { OverviewTimeline(readings, buckets) }
        val evidence = remember(timeline, now) { timeline.at(now) }
        if (toolsOnly) {
            GlucoseEvidenceCard(evidence, bg.bgInfo?.timestamp, bg.timeAgoText, stale, sources, now)
            PumpDiagnosticSummary(sources.info)
            return@Column
        }
        ActivityPanel()
        if (!LocalConfig.current.AAPSCLIENT) {
            WatchObservations(graphViewModel)
            ForecastPanel(graphViewModel, sources.info)
        }

        val iob by chipsViewModel.iobUiState.collectAsStateWithLifecycle()
        val cob by chipsViewModel.cobUiState.collectAsStateWithLifecycle()
        val sensitivity by chipsViewModel.sensitivityUiState.collectAsStateWithLifecycle()
        val status by statusViewModel.uiState.collectAsStateWithLifecycle()
        val treatment by graphViewModel.treatmentGraphFlow.collectAsStateWithLifecycle()
        val basal by graphViewModel.basalGraphFlow.collectAsStateWithLifecycle()
        val unknown = stringResource(CoreUiStrings.value_unavailable_short)
        val pumpDataTime = sources.pumpDataTime?.collectAsStateWithLifecycle()?.value
        fun recorded(at: Long?, label: String?): String =
            if (at == null || at !in 1..now || label.isNullOrBlank()) unknown else date.dateAndTimeString(at) + " · " + label

        val normal = treatment.boluses.filter { it.isValid && it.bolusType == BolusType.NORMAL && it.timestamp in 1..now }.maxByOrNull { it.timestamp }
        val smb = treatment.boluses.filter { it.isValid && it.bolusType == BolusType.SMB && it.timestamp in 1..now }.maxByOrNull { it.timestamp }
        val carbs = treatment.carbs.filter { it.isValid && it.timestamp in 1..now }.maxByOrNull { it.timestamp }
        val targetKind = stringResource(when (targetState) {
            TempTargetChipState.Active -> UiStrings.apex8_temp_target
            TempTargetChipState.Adjusted -> UiStrings.apex8_adjusted_target
            TempTargetChipState.None -> UiStrings.apex8_profile_target
        })
        val displayedAt = bg.bgInfo?.timestamp?.takeIf { it in 1..now }
        val rate = displayedAt?.let { overviewRateAt(basal.actualBasal, it) }
        val profileRate = displayedAt?.let { overviewRateAt(basal.profileBasal, it) }
        val sensor = status.sensorStatus
        val reservoir = status.insulinStatus
        val site = status.cannulaStatus
        val battery = status.batteryStatus
        val isf = when {
            sensitivity.isfTo.isNotBlank() && sensitivity.isfFrom.isNotBlank() ->
                stringResource(UiStrings.apex8_isf_pair, sensitivity.isfTo, sensitivity.isfFrom)
            sensitivity.isfTo.isNotBlank() -> sensitivity.isfTo
            // Autosens is a percentage, not an ISF. Use only a current loop value in this slot.
            else -> sources.info.isfCurrent?.takeIf { it.isNotBlank() } ?: unknown
        }
        val entries = listOf(
            OverviewMetric(
                "iob", IcPluginInsulin, stringResource(UiStrings.apex8_iob_short), iob.text,
                listOf(
                    stringResource(UiStrings.apex8_last_bolus) to recorded(normal?.timestamp, normal?.label),
                    stringResource(UiStrings.apex8_last_smb) to recorded(smb?.timestamp, smb?.label)
                )
            ),
            OverviewMetric(
                "cob", IcCarbs, stringResource(UiStrings.apex8_cob_short), cob.text,
                listOf(stringResource(UiStrings.apex8_last_carbs) to recorded(carbs?.timestamp, carbs?.label)),
                note = stringResource(UiStrings.apex8_carbs_note)
            ),
            OverviewMetric(
                "sensitivity", IcAs, stringResource(UiStrings.apex8_isf_short), isf,
                listOf(
                    stringResource(UiStrings.apex8_isf_profile) to sensitivity.isfFrom.ifBlank { sources.info.isfBase.orEmpty() },
                    stringResource(UiStrings.apex8_isf_display) to sensitivity.isfTo.ifBlank { sources.info.isfCurrent.orEmpty() }
                ), note = sensitivity.dialogText
            ),
            OverviewMetric(
                "target", IcTarget, stringResource(if (targetState == TempTargetChipState.Active) UiStrings.apex8_temp_target else UiStrings.apex8_target), target,
                listOf(
                    stringResource(UiStrings.apex8_target_kind) to targetKind.takeIf { target.isNotBlank() },
                    stringResource(UiStrings.apex8_profile) to profile
                )
            ),
            OverviewMetric(
                "basal", Icons.Default.Timeline, stringResource(UiStrings.apex8_basal),
                basalText.ifBlank { unknown },
                listOf(
                    stringResource(UiStrings.apex8_at_reading) to displayedAt?.let { date.dateAndTimeString(it) },
                    stringResource(UiStrings.apex8_graph_rate) to rate?.let { stringResource(CoreUiStrings.pump_base_basal_rate, it) },
                    stringResource(UiStrings.apex8_profile_rate) to profileRate?.let { stringResource(CoreUiStrings.pump_base_basal_rate, it) }
                )
            ),
            OverviewMetric(
                "mode", Icons.Default.Sync, stringResource(UiStrings.apex8_mode), mode,
                listOfNotNull(
                    stringResource(UiStrings.apex8_profile) to profile,
                    sources.algorithm?.let { stringResource(UiStrings.apex8_algorithm) to it },
                    if (LocalConfig.current.APS) stringResource(UiStrings.apex8_smb_setting) to
                        stringResource(if (smbSetting) UiStrings.apex8_enabled else UiStrings.apex8_disabled) else null
                ),
                note = if (LocalConfig.current.APS) stringResource(UiStrings.apex8_smb_note) else null
            ),
            OverviewMetric(
                "pump", if (status.isPatchPump) IcPatchPump else Pump, stringResource(UiStrings.apex8_pump),
                sources.pump ?: reservoir?.level,
                listOfNotNull(
                    if (!LocalConfig.current.AAPSCLIENT) stringResource(UiStrings.apex8_last_pump) to
                        pumpDataTime?.takeIf { it in 1..date.now() }?.let { date.dateAndTimeString(it) } else null,
                    pumpActivity?.takeIf { it.isNotBlank() }?.let { stringResource(UiStrings.apex8_pump_activity) to it },
                    stringResource(UiStrings.apex8_reservoir) to reservoir?.level,
                    site?.let { it.label to it.age },
                    battery?.let { it.label to it.level }
                ),
                note = listOfNotNull(
                    reservoir?.let { stringResourceOrNull(statusLevelToDescription(it.levelStatus))?.let { reason -> it.label + " · " + reason } },
                    site?.let { stringResourceOrNull(statusLevelToDescription(it.ageStatus))?.let { reason -> it.label + " · " + reason } },
                    battery?.let { stringResourceOrNull(statusLevelToDescription(it.levelStatus))?.let { reason -> it.label + " · " + reason } }
                ).joinToString("\n")
            ),
            OverviewMetric(
                "sensor", IcCgmInsert, stringResource(UiStrings.apex8_sensor), sources.glucose,
                listOf(
                    stringResource(UiStrings.apex8_sensor_age) to sensor?.age,
                    stringResource(UiStrings.apex8_sensor_battery) to sensor?.level
                ),
                note = sensor?.let { stringResourceOrNull(statusLevelToDescription(it.ageStatus)) }
            )
        )
        OverviewMetricGrid(entries, unknown)
        GlucoseEvidenceCard(evidence, bg.bgInfo?.timestamp, bg.timeAgoText, stale, sources, now)
        PumpDiagnosticSummary(sources.info)
    }
}

private data class OverviewMetric(
    val key: String,
    val icon: ImageVector,
    val title: String,
    val value: String?,
    val details: List<Pair<String, String?>>,
    val note: String? = null
)

@Composable
private fun OverviewMetricGrid(entries: List<OverviewMetric>, unknown: String) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // The layout scale on a tablet and the system font scale both affect long translated labels.
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f) * LocalAapsScale.current
        val columns = if (maxWidth >= 332.dp * scale) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            entries.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    group.forEach { item ->
                        val active = item.key == selected
                        val description = stringResource(if (active) UiStrings.apex8_expanded else UiStrings.apex8_collapsed)
                        Surface(
                            modifier = Modifier.weight(1f).fillMaxHeight().testTag("apex8-" + item.key)
                                .semantics { stateDescription = description }
                                .clickable(role = Role.Button) { selected = if (active) null else item.key },
                            shape = MaterialTheme.shapes.medium,
                            color = if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer
                        ) {
                            Column(Modifier.heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(item.title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                                    Icon(if (active) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, Modifier.size(16.dp))
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(item.icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                    Text(item.value?.takeIf { it.isNotBlank() } ?: unknown, style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
                group.firstOrNull { it.key == selected }?.let { item ->
                    Surface(Modifier.fillMaxWidth().testTag("apex8-detail-" + item.key),
                        shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val detailTitle = when (item.key) {
                                "iob" -> stringResource(UiStrings.apex8_iob)
                                "cob" -> stringResource(UiStrings.apex8_cob)
                                "sensitivity" -> stringResource(UiStrings.apex8_sensitivity)
                                else -> item.title
                            }
                            Text(detailTitle, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                            item.details.forEach { (label, value) -> EvidenceField(label, value?.takeIf { it.isNotBlank() } ?: unknown) }
                            item.note?.takeIf { it.isNotBlank() }?.let {
                                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EvidenceField(label: String, value: String) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun GlucoseEvidenceCard(
    evidence: OverviewEvidence,
    displayedAt: Long?,
    age: String,
    stale: Boolean,
    sources: OverviewSources,
    now: Long
) {
    val date = LocalDateUtil.current
    val units = LocalProfileUtil.current.units
    val formatter = LocalDecimalFormatter.current
    val unknown = stringResource(CoreUiStrings.value_unavailable_short)
    fun pointText(point: BgDataPoint?): String {
        if (point == null) return unknown
        val text = if (units == GlucoseUnit.MGDL) formatter.to0Decimal(point.value) else formatter.to1Decimal(point.value)
        return text + " " + units.displayLabel + " · " + date.dateAndTimeString(point.timestamp)
    }
    val gap = evidence.longest
    val spacing = gap?.let { ((it.end - it.start) / 60_000L).toInt() }
    val duration = when {
        spacing == null -> unknown
        spacing == 0 -> stringResource(UiStrings.apex8_under_minute)
        spacing < 60 -> stringResource(UiStrings.apex8_minutes, spacing)
        else -> stringResource(UiStrings.apex8_hours_minutes, spacing / 60, spacing % 60)
    }
    val coverage = stringResource(UiStrings.apex8_hours_seen, evidence.hours.count { it })
    var showReadings by rememberSaveable { mutableStateOf(false) }
    val historyState = stringResource(if (showReadings) UiStrings.apex8_expanded else UiStrings.apex8_collapsed)
    Surface(Modifier.fillMaxWidth().testTag("apex8-glucose-history"),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("apex8-reading-toggle")
                    .semantics { stateDescription = historyState }
                    .clickable(role = Role.Button) { showReadings = !showReadings },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(stringResource(UiStrings.apex8_data_title), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                if (gap != null) Text(stringResource(UiStrings.apex8_max_interval, duration), style = MaterialTheme.typography.bodySmall)
                Icon(if (showReadings) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            }
            if (!showReadings) return@Column
            CgmAppButton()
            if (stale || displayedAt == null || displayedAt !in 1..now) {
                val status = when {
                    displayedAt == null -> UiStrings.apex8_no_glucose
                    displayedAt !in 1..now -> UiStrings.apex8_invalid_time
                    else -> UiStrings.apex8_old_reading
                }
                Text(stringResource(status), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge)
            }
            sources.glucoseWarning?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            val shown = displayedAt?.takeIf { it in 1..now }?.let { date.dateAndTimeString(it) }
            EvidenceField(stringResource(UiStrings.apex8_overview_time), if (shown != null) listOf(shown, age).filter(String::isNotBlank).joinToString(" · ") else unknown)
            EvidenceField(
                stringResource(UiStrings.apex8_recorded_reading),
                if (evidence.conflictingLatest) stringResource(UiStrings.apex8_conflict) else pointText(evidence.lastReading)
            )
            EvidenceField(
                stringResource(if (evidence.lastBucket?.filledGap == true) UiStrings.apex8_filled_point else UiStrings.apex8_grid_point),
                pointText(evidence.lastBucket)
            )
            Text(stringResource(UiStrings.apex8_graph_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            sources.info.forecast?.let { review ->
                if (!stale) evidence.sensorTiming(review.sampleAt, review.calculatedAt, now)?.let { timing ->
                    EvidenceField(stringResource(UiStrings.apex9_sensor_timing),
                        stringResource(UiStrings.apex9_sensor_clocks, date.timeStringWithSeconds(timing.reading),
                            date.timeStringWithSeconds(timing.input), date.timeStringWithSeconds(timing.calculated)))
                    val note = when {
                        timing.newerThanCalculation -> UiStrings.apex9_sensor_after
                        timing.reading > timing.input -> UiStrings.apex9_sensor_grid_before
                        timing.reading < timing.input -> UiStrings.apex9_sensor_grid_after
                        else -> UiStrings.apex9_sensor_same
                    }
                    Text(stringResource(note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider()
            Text(stringResource(UiStrings.apex8_window_title, evidence.timestamps),
                style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            Row(Modifier.fillMaxWidth().height(22.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                evidence.hours.forEach { present ->
                    Spacer(
                        Modifier.weight(1f).fillMaxHeight(if (present) 1f else 0.18f)
                            .background(if (present) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, RoundedCornerShape(3.dp))
                    )
                }
            }
            Text(coverage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (gap != null) {
                EvidenceField(
                    stringResource(UiStrings.apex8_longest),
                    duration + " · " + date.dateAndTimeRangeString(gap.start, gap.end)
                )
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}
