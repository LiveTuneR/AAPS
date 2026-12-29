package app.aaps.ui.compose.careDialog

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings as S
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class Choice(val label: String, val device: BluetoothDevice)

@SuppressLint("MissingPermission")
private fun choices(context: Context): List<Choice> =
    context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
        .filter { it.type == BluetoothDevice.DEVICE_TYPE_LE || it.type == BluetoothDevice.DEVICE_TYPE_DUAL }
        .map {
            val label = it.name.orEmpty().replace(Regex("[\\p{Cc}\\p{Cf}]"), " ").take(60)
            Choice(label + " · …" + it.address.takeLast(5), it)
        }.sortedBy { it.label }

@Composable
internal actual fun MeterButton() {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var open by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        denied = !allowed
        open = true
    }
    TextButton(onClick = {
        val access = Manifest.permission.BLUETOOTH_CONNECT
        if (ContextCompat.checkSelfPermission(context, access) == PackageManager.PERMISSION_GRANTED) {
            denied = false
            open = true
        } else permission.launch(access)
    }, modifier = Modifier.fillMaxWidth().testTag("meter-open")) {
        Text(stringResource(S.apex9_meter_open))
    }
    if (!open) return
    var devices by remember { mutableStateOf<List<Choice>?>(null) }
    var choice by remember { mutableStateOf<Choice?>(null) }
    var result by remember { mutableStateOf<MeterResult?>(null) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) open = false
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(choice) {
        if (denied) return@LaunchedEffect
        val selected = choice
        if (selected == null) {
            try { devices = withContext(Dispatchers.IO) { choices(context) } }
            catch (_: SecurityException) { denied = true }
        } else result = withContext(Dispatchers.IO) { readLastMeter(context, selected.device) }
    }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(S.apex9_meter_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    denied -> Text(stringResource(S.apex9_meter_access))
                    choice != null -> {
                        Text(choice!!.label)
                        MeterResultText(result)
                    }
                    devices == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    devices.isNullOrEmpty() -> Text(stringResource(S.apex9_meter_none))
                    else -> {
                        Text(stringResource(S.apex9_meter_intro))
                        devices.orEmpty().forEach { item ->
                            OutlinedButton(onClick = { if (choice == null) choice = item },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(item.label) }
                        }
                    }
                }
                Text(stringResource(S.apex9_meter_notice), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { open = false }) {
                Text(stringResource(if (choice != null && result == null) S.apex9_meter_stop else S.apex9_meter_close))
            }
        }
    )
}

@Composable
internal fun MeterResultText(result: MeterResult?) {
    if (result is MeterResult.Read) {
        val r = result.record
        val units = stringResource(if (r.mmol) S.apex9_meter_mmol else S.apex9_meter_mg)
        Text(r.value.toPlainString() + " " + units, style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(S.apex9_meter_record, r.local.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)), r.sequence))
    } else {
        Text(stringResource(when (result) {
            MeterResult.NoRecords -> S.apex9_meter_empty
            MeterResult.Unsupported -> S.apex9_meter_unsupported
            MeterResult.Failed -> S.apex9_meter_failed
            MeterResult.Ambiguous -> S.apex9_meter_invalid
            MeterResult.Timeout -> S.apex9_meter_timeout
            else -> S.apex9_meter_loading
        }))
    }
}
