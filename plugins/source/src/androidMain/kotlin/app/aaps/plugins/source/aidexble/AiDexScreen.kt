package app.aaps.plugins.source.aidexble

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.plugins.source.R
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import java.text.DateFormat
import java.util.Date

internal fun AiDexState.message(): Int = when (this) {
    AiDexState.OFF -> R.string.aidex_ble_off
    AiDexState.SEARCHING -> R.string.aidex_ble_search
    AiDexState.CONNECTING -> R.string.aidex_ble_connecting
    AiDexState.PAIRING -> R.string.aidex_ble_pair
    AiDexState.WAITING -> R.string.aidex_ble_waiting
    AiDexState.LIVE -> R.string.aidex_ble_live
    AiDexState.HISTORY -> R.string.aidex_ble_loading
    AiDexState.NO_SIGNAL -> R.string.aidex_ble_signal
    AiDexState.BOND -> R.string.aidex_ble_bond
    AiDexState.SESSION -> R.string.aidex_ble_clock
    AiDexState.EXPIRED -> R.string.aidex_ble_expired
    AiDexState.PERMISSION -> R.string.aidex_ble_permission
    AiDexState.RADIO_OFF -> R.string.aidex_ble_radio
    AiDexState.MULTIPLE -> R.string.aidex_ble_multiple
    AiDexState.UNSUPPORTED -> R.string.aidex_ble_unsupported
    AiDexState.STORAGE -> R.string.aidex_ble_storage
    AiDexState.CONFLICT -> R.string.aidex_ble_conflict
}

internal class AiDexScreen(private val plugin: AiDexDirectPlugin) : ComposablePluginContent {
    @Composable
    override fun Render(setToolbarConfig: (ToolbarConfig) -> Unit, onNavigateBack: () -> Unit, onSettings: (() -> Unit)?) {
        DirectSensorScreen(plugin)
    }
}

@Composable
private fun DirectSensorScreen(plugin: AiDexDirectPlugin) {
    val context = LocalContext.current
    val current by plugin.screen.collectAsStateWithLifecycle()
    var serial by remember(plugin) { mutableStateOf(plugin.savedSerial()) }
    var consent by remember(plugin) { mutableStateOf(false) }
    val color = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(stringResource(R.string.aidex_ble_title), style = MaterialTheme.typography.headlineSmall)
        val healthy = current.state in setOf(AiDexState.LIVE, AiDexState.HISTORY)
        Surface(
            color = if (healthy) color.primaryContainer else color.surfaceVariant,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(current.state.message()), style = MaterialTheme.typography.titleMedium)
                if (current.lastSample > 0) Text(stringResource(R.string.aidex_ble_at,
                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(current.lastSample))))
                if (current.recovered > 0) Text(stringResource(R.string.aidex_ble_history, current.recovered))
                if (current.historyIncomplete) Text(stringResource(R.string.aidex_ble_incomplete))
            }
        }
        if (current.state == AiDexState.PERMISSION || current.state == AiDexState.BOND) {
            OutlinedButton(onClick = {
                val intent = if (current.state == AiDexState.PERMISSION)
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
                else Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                if (intent.resolveActivity(context.packageManager) != null) context.startActivity(intent)
            }) { Text(stringResource(R.string.aidex_ble_settings)) }
        }
        Text(stringResource(R.string.aidex_ble_description), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            value = serial,
            onValueChange = { serial = it.trim().uppercase().take(24); consent = false },
            label = { Text(stringResource(R.string.aidex_ble_serial)) },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = consent, onCheckedChange = { consent = it })
            Text(stringResource(R.string.aidex_ble_exclusive), style = MaterialTheme.typography.bodyMedium)
        }
        Button(
            enabled = consent && isSelectedSensor(serial, serial),
            onClick = { plugin.connect(serial); consent = false },
            modifier = Modifier.fillMaxWidth()
        ) { Text(stringResource(R.string.aidex_ble_connect)) }
        if (current.state != AiDexState.OFF) OutlinedButton(
            onClick = { plugin.forget(); serial = ""; consent = false },
            modifier = Modifier.fillMaxWidth()
        ) { Text(stringResource(R.string.aidex_ble_forget)) }
    }
}
