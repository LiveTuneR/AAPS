package app.aaps.plugins.source.sibionics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.preference.CollapsibleCardSectionContent
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The low and high glucose alarms on the plugin screen: a switch, a threshold and a snooze time
 * for each, one schedule for both, and "all alarms off" for a time.
 */
@Composable
internal fun SibionicsGlucoseAlarmBlock(plugin: SibionicsPlugin) {
    var open by rememberSaveable { mutableStateOf(false) }
    val settings = remember { plugin.glucoseAlarms.settings() }
    var lowOn by remember { mutableStateOf(settings.lowOn) }
    var highOn by remember { mutableStateOf(settings.highOn) }
    val summary = listOfNotNull(
        if (lowOn) TextRef.Literal("↓ " + plugin.glucoseText(plugin.glucoseAlarms.settings().lowMgdl)) else null,
        if (highOn) TextRef.Literal("↑ " + plugin.glucoseText(plugin.glucoseAlarms.settings().highMgdl)) else null,
    ).ifEmpty { listOf(TextRef.AndroidRes(R.string.sibionics_end_alarm_off)) }
    CollapsibleCardSectionContent(
        title = TextRef.AndroidRes(R.string.sibionics_glucose_alarm_section),
        summaryItems = summary,
        expanded = open,
        onToggle = { open = !open },
        icon = Icons.Filled.NotificationsActive,
    ) {
        BlockColumn {
            Text(stringResource(R.string.sibionics_glucose_alarm_summary), style = MaterialTheme.typography.bodySmall)
            AlarmPart(plugin, SibionicsGlucoseAlarmKind.LOW, lowOn) { lowOn = it }
            HorizontalDivider()
            AlarmPart(plugin, SibionicsGlucoseAlarmKind.HIGH, highOn) { highOn = it }
            HorizontalDivider()
            SchedulePart(plugin)
            HorizontalDivider()
            AllOffPart(plugin)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlarmPart(plugin: SibionicsPlugin, kind: SibionicsGlucoseAlarmKind, on: Boolean, onChange: (Boolean) -> Unit) {
    val label = if (kind == SibionicsGlucoseAlarmKind.LOW) R.string.sibionics_glucose_alarm_low else R.string.sibionics_glucose_alarm_high
    SwitchRow(stringResource(label), on) {
        onChange(it)
        plugin.glucoseAlarms.setOn(kind, it)
    }
    if (!on) return
    val mmol = plugin.glucoseUnits() == GlucoseUnit.MMOL
    val range = SibionicsGlucoseAlarms.thresholdRangeMgdl(kind)
    var mgdl by remember(kind) { mutableIntStateOf(plugin.glucoseAlarms.threshold(kind)) }
    Text(stringResource(R.string.sibionics_glucose_alarm_threshold, plugin.glucoseText(mgdl)), style = MaterialTheme.typography.bodyMedium)
    // In mmol/L the slider moves by 0.1 mmol/L, in mg/dL by 1 mg/dL.
    val toSlider = { value: Int -> if (mmol) value / MGDL_PER_MMOL else value.toDouble() }
    val fromSlider = { value: Float -> if (mmol) (((value * 10).roundToInt() / 10.0) * MGDL_PER_MMOL).roundToInt() else value.roundToInt() }
    val start = toSlider(range.first).toFloat()
    val end = toSlider(range.last).toFloat()
    val steps = if (mmol) ((end - start) * 10).roundToInt() - 1 else range.last - range.first - 1
    Slider(
        value = toSlider(mgdl).toFloat().coerceIn(start, end),
        onValueChange = { mgdl = fromSlider(it).coerceIn(range.first, range.last) },
        valueRange = start..end,
        steps = steps,
        onValueChangeFinished = { plugin.glucoseAlarms.setThreshold(kind, mgdl) },
    )
    var snooze by remember(kind) { mutableIntStateOf(plugin.glucoseAlarms.defaultSnoozeMinutes(kind)) }
    Text(stringResource(R.string.sibionics_glucose_alarm_default_snooze), style = MaterialTheme.typography.bodyMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
        (DEFAULT_SNOOZE_CHOICES + snooze).distinct().sorted().forEach { minutes ->
            FilterChip(
                selected = snooze == minutes,
                onClick = {
                    snooze = minutes
                    plugin.glucoseAlarms.setDefaultSnooze(kind, minutes)
                },
                label = { Text(snoozeLabel(minutes)) },
            )
        }
    }
    var until by remember(kind) { mutableLongStateOf(plugin.glucoseAlarms.snoozedUntil(kind)) }
    PauseRow(
        untilMs = until,
        untilText = R.string.sibionics_glucose_alarm_snoozed_until,
        pickText = R.string.sibionics_glucose_alarm_snooze_title,
        choices = SibionicsSnoozeActivity.SNOOZE_CHOICES,
        onPick = { minutes ->
            plugin.glucoseAlarms.snooze(kind, minutes)
            until = plugin.glucoseAlarms.snoozedUntil(kind)
        },
        onTurnOn = {
            plugin.glucoseAlarms.unsnooze(kind)
            until = 0L
        },
    )
}

/**
 * While a pause runs: until when, and a button to end it. Otherwise: the times to start one.
 * Used for the snooze of one alarm and for "all alarms off".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PauseRow(untilMs: Long, untilText: Int, pickText: Int, choices: List<Int>, onPick: (Int) -> Unit, onTurnOn: () -> Unit) {
    if (untilMs > 0L) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                stringResource(untilText, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(untilMs))),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onTurnOn) { Text(stringResource(R.string.sibionics_glucose_alarm_turn_on)) }
        }
        return
    }
    Text(stringResource(pickText), style = MaterialTheme.typography.bodyMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
        choices.forEach { minutes ->
            FilterChip(selected = false, onClick = { onPick(minutes) }, label = { Text(snoozeLabel(minutes)) })
        }
    }
}

@Composable
private fun SchedulePart(plugin: SibionicsPlugin) {
    val settings = remember { plugin.glucoseAlarms.settings() }
    var mode by remember { mutableStateOf(settings.scheduleMode) }
    var from by remember { mutableIntStateOf(settings.fromMinute) }
    var to by remember { mutableIntStateOf(settings.toMinute) }
    Text(stringResource(R.string.sibionics_glucose_alarm_schedule), style = MaterialTheme.typography.bodyMedium)
    SibionicsAlarmScheduleMode.entries.forEach { candidate ->
        val pick = {
            mode = candidate
            plugin.glucoseAlarms.setSchedule(candidate, from, to)
        }
        Row(
            modifier = Modifier.fillMaxWidth().selectable(selected = mode == candidate, onClick = pick),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = mode == candidate, onClick = pick)
            Text(stringResource(scheduleLabel(candidate)), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (mode == SibionicsAlarmScheduleMode.OFF) return
    TimeSlider(stringResource(R.string.sibionics_glucose_alarm_from, timeOfDay(from)), from, { from = it }) { plugin.glucoseAlarms.setSchedule(mode, from, to) }
    TimeSlider(stringResource(R.string.sibionics_glucose_alarm_to, timeOfDay(to)), to, { to = it }) { plugin.glucoseAlarms.setSchedule(mode, from, to) }
}

/** A time of day in steps of half an hour. */
@Composable
private fun TimeSlider(label: String, minute: Int, onChange: (Int) -> Unit, onDone: () -> Unit) {
    Text(label, style = MaterialTheme.typography.bodySmall)
    Slider(
        value = (minute / HALF_HOUR).toFloat(),
        onValueChange = { onChange(it.roundToInt() * HALF_HOUR) },
        valueRange = 0f..(DAY_STEPS - 1).toFloat(),
        steps = DAY_STEPS - 2,
        onValueChangeFinished = onDone,
    )
}

@Composable
private fun AllOffPart(plugin: SibionicsPlugin) {
    var until by remember { mutableLongStateOf(plugin.glucoseAlarms.allOffUntil()) }
    PauseRow(
        untilMs = until,
        untilText = R.string.sibionics_glucose_alarm_all_off_until,
        pickText = R.string.sibionics_glucose_alarm_all_off,
        choices = ALL_OFF_CHOICES,
        onPick = { minutes ->
            plugin.glucoseAlarms.allOff(minutes)
            until = plugin.glucoseAlarms.allOffUntil()
        },
        onTurnOn = {
            plugin.glucoseAlarms.allOff(0)
            until = 0L
        },
    )
}

/** "15 minutes" below an hour, "2 hours" from an hour. */
@Composable
internal fun snoozeLabel(minutes: Int): String =
    if (minutes < 60 || minutes % 60 != 0) pluralStringResource(R.plurals.sibionics_minutes, minutes, minutes)
    else pluralStringResource(R.plurals.sibionics_hours, minutes / 60, minutes / 60)

private fun scheduleLabel(mode: SibionicsAlarmScheduleMode): Int = when (mode) {
    SibionicsAlarmScheduleMode.OFF          -> R.string.sibionics_glucose_alarm_schedule_off
    SibionicsAlarmScheduleMode.SOUND_INSIDE -> R.string.sibionics_glucose_alarm_schedule_sound_inside
    SibionicsAlarmScheduleMode.QUIET_INSIDE -> R.string.sibionics_glucose_alarm_schedule_quiet_inside
}

private fun timeOfDay(minute: Int): String = String.format(Locale.getDefault(), "%02d:%02d", minute / 60, minute % 60)

private const val MGDL_PER_MMOL = 18.0
private const val HALF_HOUR = 30
private const val DAY_STEPS = 48

/** Snooze times for the snooze button of each alarm, in minutes. */
private val DEFAULT_SNOOZE_CHOICES = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120)

/** Times for "all alarms off", in minutes. */
private val ALL_OFF_CHOICES = listOf(30, 60, 120, 240, 480)
