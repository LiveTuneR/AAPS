package app.aaps.plugins.source.sibionics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.preference.CollapsibleCardSectionContent
import java.util.Locale

/**
 * The settings of the driver. The algorithm and the sensitivity change the emitted values. They
 * are here and not in the generic preference screen, so a model is described in words and the
 * sensitivity is set with a slider. Both apply at once: the driver starts again with a fresh
 * algorithm state that is rebuilt from the source journal.
 *
 * The end-of-session warning is independent of the glucose alarms.
 * They apply at once and do not touch the connection.
 *
 * Each block is closed until the user taps it, and shows its current choice while closed.
 */
@Composable
internal fun SibionicsSettingsBlocks(plugin: SibionicsPlugin, record: SibionicsRegistry.SensorRecord?) {
    val sensorId = record?.sensorId
    var algorithmOpen by rememberSaveable { mutableStateOf(false) }
    var sensitivityOpen by rememberSaveable { mutableStateOf(false) }

    var model by remember(sensorId) { mutableStateOf(plugin.currentModel()) }
    var calibrated by remember(sensorId) { mutableStateOf(plugin.sensorCalibration()) }
    var override by remember(sensorId) { mutableStateOf(plugin.currentSensitivityOverride() != null) }
    val autoSensitivity = remember(sensorId) { plugin.autoSensitivity() }
    var sensitivity by remember(sensorId) {
        mutableStateOf(plugin.currentSensitivityOverride() ?: autoSensitivity ?: DEFAULT_SENSITIVITY)
    }

    CollapsibleCardSectionContent(
        title = TextRef.AndroidRes(R.string.sibionics_algorithm_section),
        summaryItems = listOf(TextRef.AndroidRes(modelLabel(model))),
        expanded = algorithmOpen,
        onToggle = { algorithmOpen = !algorithmOpen },
        icon = Icons.Filled.Settings,
    ) {
        BlockColumn {
            Text(stringResource(R.string.sibionics_algorithm_model_summary), style = MaterialTheme.typography.bodySmall)
            SibionicsCustomAlgorithmModel.entries.forEach { candidate ->
                val pick = {
                    model = candidate
                    plugin.setAlgorithm(candidate, calibrated)
                }
                Row(
                    modifier = Modifier.fillMaxWidth().selectable(selected = model == candidate, onClick = pick),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = model == candidate, onClick = pick)
                    Text(stringResource(modelLabel(candidate)), style = MaterialTheme.typography.bodyMedium)
                }
            }
            SwitchRow(stringResource(R.string.sibionics_sensor_calibration), calibrated) {
                calibrated = it
                plugin.setAlgorithm(model, it)
            }
            Text(stringResource(R.string.sibionics_sensor_calibration_summary), style = MaterialTheme.typography.bodySmall)
            if (calibrated && plugin.aapsCalibrationActive()) {
                Text(
                    stringResource(R.string.sibionics_sensor_calibration_paused),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }

    CollapsibleCardSectionContent(
        title = TextRef.AndroidRes(R.string.sibionics_sensitivity_section),
        summaryItems = listOf(TextRef.Literal(formatSensitivity(if (override) sensitivity else autoSensitivity ?: sensitivity))),
        expanded = sensitivityOpen,
        onToggle = { sensitivityOpen = !sensitivityOpen },
        icon = Icons.Filled.Settings,
    ) {
        BlockColumn {
            if (autoSensitivity != null) {
                Text(
                    stringResource(R.string.sibionics_sensitivity_auto, formatSensitivity(autoSensitivity)),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            SwitchRow(stringResource(R.string.sibionics_sensitivity_override_title), override) { enabled ->
                override = enabled
                if (enabled) {
                    sensitivity = autoSensitivity ?: sensitivity
                    plugin.setSensitivityOverride(sensitivity)
                } else {
                    plugin.setSensitivityOverride(null)
                }
            }
            if (override) {
                Slider(
                    value = sensitivity,
                    onValueChange = { sensitivity = it },
                    valueRange = 0.8f..2.5f,
                    steps = 33,
                    onValueChangeFinished = { plugin.setSensitivityOverride(sensitivity) },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(formatSensitivity(sensitivity), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = {
                        override = false
                        plugin.setSensitivityOverride(null)
                    }) { Text(stringResource(R.string.sibionics_sensitivity_use_auto)) }
                }
            }
            Text(stringResource(R.string.sibionics_sensitivity_override_summary), style = MaterialTheme.typography.bodySmall)
        }
    }

    SibionicsGlucoseAlarmBlock(plugin)
    EndAlarmBlock(plugin)
}

@Composable
private fun EndAlarmBlock(plugin: SibionicsPlugin) {
    var open by rememberSaveable { mutableStateOf(false) }
    var hours by remember { mutableStateOf(plugin.endAlarmHours()) }
    CollapsibleCardSectionContent(
        title = TextRef.AndroidRes(R.string.sibionics_end_alarm_section),
        summaryItems = listOf(TextRef.Literal(endAlarmLabel(hours))),
        expanded = open,
        onToggle = { open = !open },
        icon = Icons.Filled.Notifications,
    ) {
        BlockColumn {
            Text(stringResource(R.string.sibionics_end_alarm_summary), style = MaterialTheme.typography.bodySmall)
            // A value kept from before that is not in the list is shown too, so the choice is never empty.
            (END_ALARM_CHOICES + hours).distinct().sorted().forEach { candidate ->
                val pick = {
                    hours = candidate
                    plugin.setEndAlarmHours(candidate)
                }
                Row(
                    modifier = Modifier.fillMaxWidth().selectable(selected = hours == candidate, onClick = pick),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = hours == candidate, onClick = pick)
                    Text(endAlarmLabel(candidate), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun endAlarmLabel(hours: Int): String =
    if (hours > 0) pluralStringResource(R.plurals.sibionics_hours, hours, hours) else stringResource(R.string.sibionics_end_alarm_off)

@Composable
internal fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun modelLabel(model: SibionicsCustomAlgorithmModel): Int = when (model) {
    SibionicsCustomAlgorithmModel.STOCK                -> R.string.sibionics_model_stock
    SibionicsCustomAlgorithmModel.STATE_MODEL          -> R.string.sibionics_model_state
    SibionicsCustomAlgorithmModel.BALANCED_TRACKER     -> R.string.sibionics_model_balanced
    SibionicsCustomAlgorithmModel.RESPONSIVE_ESTIMATOR -> R.string.sibionics_model_responsive
    SibionicsCustomAlgorithmModel.ADAPTIVE_V2          -> R.string.sibionics_model_adaptive_v2
}

private fun formatSensitivity(value: Float): String = String.format(Locale.getDefault(), "%.2f", value)

private const val DEFAULT_SENSITIVITY = 1.6f

/** Hours before the end of the sensor the user can choose for the alarm; 0 is off. */
private val END_ALARM_CHOICES = listOf(0, 2, 6, 12, 24)
