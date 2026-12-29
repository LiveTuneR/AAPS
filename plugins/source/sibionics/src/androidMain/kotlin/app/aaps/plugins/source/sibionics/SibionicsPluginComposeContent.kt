package app.aaps.plugins.source.sibionics

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.dialogs.OkCancelDialog
import app.aaps.core.ui.compose.preference.CollapsibleCardSectionContent
import app.aaps.core.ui.compose.preference.ProvidePreferenceTheme

/**
 * Plugin screen, in blocks. "Connection" is what happens now: the state of the link, the last
 * reading, and the button that connects again. "Sensor" is what the sensor is: its name, type
 * and life, with the buttons that pair a sensor and forget it. The settings blocks are in
 * SibionicsSettingsBlocks.kt and open on a tap.
 */
internal class SibionicsPluginComposeContent(private val plugin: SibionicsPlugin) : ComposablePluginContent {

    @Composable
    override fun Render(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onSettings: (() -> Unit)?,
    ) {
        var pairing by rememberSaveable { mutableStateOf(false) }
        var askToPair by rememberSaveable { mutableStateOf(false) }
        var askToForget by rememberSaveable { mutableStateOf(false) }
        if (pairing) {
            // The sensor is let go for as long as the wizard is on screen, however it is left.
            // A finished pairing has already started the driver, so resume does nothing then.
            DisposableEffect(Unit) {
                plugin.pauseForPairing()
                onDispose { plugin.resumeAfterPairing() }
            }
            SibionicsPairWizard(
                onPair = { request ->
                    SibionicsPairingRequest.submit(request)
                    pairing = false
                },
                onLeave = { pairing = false },
            )
            return
        }
        var record by remember { mutableStateOf(plugin.activeRecord()) }

        // The section cards read their styling from a composition local that only the plugin
        // preferences screen provides by itself, so this screen provides it.
        ProvidePreferenceTheme {
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (record != null) LinkBlock()
                SensorBlock(
                    record,
                    onPair = { if (record == null) pairing = true else askToPair = true },
                    onForget = { askToForget = true },
                )
                SibionicsSettingsBlocks(plugin, record)
            }
        }

        if (askToPair) {
            OkCancelDialog(
                title = stringResource(R.string.sibionics_pair_new_sensor),
                message = stringResource(R.string.sibionics_pair_new_sensor_message),
                onConfirm = {
                    askToPair = false
                    pairing = true
                },
                onDismiss = { askToPair = false },
            )
        }
        if (askToForget) {
            OkCancelDialog(
                title = stringResource(R.string.sibionics_forget_sensor),
                message = stringResource(R.string.sibionics_forget_sensor_message),
                onConfirm = {
                    askToForget = false
                    plugin.forgetSensor()
                    record = plugin.activeRecord()
                },
                onDismiss = { askToForget = false },
            )
        }
    }

    /** What happens now: the state of the link, the error of the driver if there is one, the last reading, the battery, and "connect again". */
    @Composable
    private fun LinkBlock() {
        val state by plugin.linkState.collectAsStateWithLifecycle()
        val lastReadingMs by plugin.lastReadingMs.collectAsStateWithLifecycle()
        val driverError by plugin.driverError.collectAsStateWithLifecycle()
        CollapsibleCardSectionContent(
            title = TextRef.AndroidRes(R.string.sibionics_section_link),
            expanded = true,
            onToggle = {},
            icon = Icons.Filled.Bluetooth,
            collapsible = false,
        ) {
            BlockColumn {
                Text(
                    stringResource(stateText(state)),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (state == SibionicsLinkState.SIGN_IN_FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
                driverError?.let {
                    Text(
                        stringResource(R.string.sibionics_driver_error, it),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                RowDivider()
                InfoRow(
                    stringResource(R.string.sibionics_row_last_reading),
                    if (lastReadingMs > 0L) dateAndTime(LocalContext.current, lastReadingMs) else stringResource(R.string.sibionics_no_reading),
                )
                if (plugin.sensorBatteryLevel >= 0) {
                    RowDivider()
                    InfoRow(
                        stringResource(R.string.sibionics_row_battery),
                        stringResource(R.string.sibionics_battery_value, plugin.sensorBatteryLevel),
                    )
                }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth().padding(top = AapsSpacing.large),
                    onClick = { plugin.reconnectNow() },
                ) { Text(stringResource(R.string.sibionics_reconnect)) }
            }
        }
    }

    /** What the sensor is: its name, type and address, when it started and when it ends. */
    @Composable
    private fun SensorBlock(record: SibionicsRegistry.SensorRecord?, onPair: () -> Unit, onForget: () -> Unit) {
        CollapsibleCardSectionContent(
            title = TextRef.AndroidRes(R.string.sibionics_setup_title),
            expanded = true,
            onToggle = {},
            icon = Icons.Filled.Info,
            collapsible = false,
        ) {
            BlockColumn {
                if (record == null) {
                    Text(stringResource(R.string.sibionics_no_sensor), style = MaterialTheme.typography.bodyMedium)
                } else {
                    val state by plugin.linkState.collectAsStateWithLifecycle()
                    val lastReadingMs by plugin.lastReadingMs.collectAsStateWithLifecycle()
                    InfoRow(stringResource(R.string.sibionics_row_name), record.displayName)
                    RowDivider()
                    InfoRow(stringResource(R.string.sibionics_row_type), record.variant.displayLabel)
                    RowDivider()
                    InfoRow(stringResource(R.string.sibionics_row_address), record.address)
                    RowDivider()
                    // Read again on every new state: the sensor reports its start during the first connection.
                    SensorLifeRows(remember(record.sensorId, state, lastReadingMs) { plugin.sensorLife() })
                }
                Button(
                    modifier = Modifier.fillMaxWidth().padding(top = AapsSpacing.large),
                    onClick = onPair,
                ) { Text(stringResource(if (record == null) R.string.sibionics_pair_sensor else R.string.sibionics_pair_new_sensor)) }
                if (record != null) {
                    TextButton(modifier = Modifier.fillMaxWidth(), onClick = onForget) {
                        Text(stringResource(R.string.sibionics_forget_sensor), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    /** When the sensor started, when it ends and how long is left. */
    @Composable
    private fun SensorLifeRows(life: SibionicsSensorLife?) {
        val context = LocalContext.current
        val startLabel = stringResource(R.string.sibionics_row_started)
        if (life == null) {
            InfoRow(startLabel, stringResource(R.string.sibionics_start_unknown))
            return
        }
        InfoRow(startLabel, dateAndTime(context, life.startMs))
        RowDivider()
        val endLabel = stringResource(R.string.sibionics_row_works_until)
        val endMs = life.endMs
        if (endMs == null) {
            InfoRow(endLabel, stringResource(R.string.sibionics_end_unknown))
            return
        }
        InfoRow(endLabel, dateAndTime(context, endMs))
        RowDivider()
        val now = System.currentTimeMillis()
        val leftLabel = stringResource(R.string.sibionics_row_time_left)
        if (life.isOver(now)) {
            InfoRow(leftLabel, stringResource(R.string.sibionics_time_over), MaterialTheme.colorScheme.error)
        } else {
            val days = life.daysLeft(now)
            val hours = life.hoursLeft(now)
            InfoRow(
                leftLabel,
                if (days > 0) pluralStringResource(R.plurals.sibionics_days, days, days)
                else pluralStringResource(R.plurals.sibionics_hours, hours, hours),
            )
        }
    }

    private fun stateText(state: SibionicsLinkState): Int = when (state) {
        SibionicsLinkState.STOPPED         -> R.string.sibionics_state_stopped
        SibionicsLinkState.CONNECTING      -> R.string.sibionics_state_connecting
        SibionicsLinkState.SIGNING_IN      -> R.string.sibionics_state_signing_in
        SibionicsLinkState.SIGNED_IN       -> R.string.sibionics_state_signed_in
        SibionicsLinkState.REQUESTING_DATA -> R.string.sibionics_state_requesting_data
        SibionicsLinkState.STREAMING       -> R.string.sibionics_state_streaming
        SibionicsLinkState.RESETTING       -> R.string.sibionics_state_resetting
        SibionicsLinkState.SIGN_IN_FAILED  -> R.string.sibionics_state_sign_in_failed
        SibionicsLinkState.LOST            -> R.string.sibionics_state_lost
    }

    private fun dateAndTime(context: Context, timeMs: Long): String =
        DateUtils.formatDateTime(context, timeMs, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME)
}

/** The inside of a block, with the same margins in every block. */
@Composable
internal fun BlockColumn(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = AapsSpacing.extraLarge, vertical = AapsSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
    ) { content() }
}

/** Label on the left, value on the right, as AAPS draws its pump rows. */
@Composable
internal fun InfoRow(label: String, value: String, valueColor: Color = MaterialTheme.colorScheme.onSurface) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = valueColor,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1.4f),
        )
    }
}

@Composable
internal fun RowDivider() {
    HorizontalDivider(modifier = Modifier.padding(vertical = AapsSpacing.small), color = MaterialTheme.colorScheme.outlineVariant)
}
