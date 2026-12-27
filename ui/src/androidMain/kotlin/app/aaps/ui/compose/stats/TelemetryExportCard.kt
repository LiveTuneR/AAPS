package app.aaps.ui.compose.stats

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.aaps.core.interfaces.telemetry.TherapyTelemetry
import app.aaps.core.interfaces.telemetry.TherapyTelemetryOwner
import app.aaps.core.ui.compose.AapsCard
import app.aaps.ui.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TelemetryExportCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val telemetry = (context as? TherapyTelemetryOwner)?.therapyTelemetry ?: return
    val health by telemetry.health.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    var exportDays by rememberSaveable { mutableIntStateOf(0) }
    var status by remember { mutableIntStateOf(0) }
    val periods = listOf(1, 7, health.retentionDays).filter { it <= health.retentionDays }.distinct()
    val days = selected.takeIf { it in periods } ?: health.retentionDays
    val target = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                saveArchive(context, uri, telemetry, exportDays)
                status = R.string.therapy_export_done
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status = R.string.therapy_export_failed
            } finally {
                busy = false
            }
        }
    }
    AapsCard(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.therapy_export_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.therapy_export_detail), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (health.storagePressure || health.lastErrorType != null || health.writerDrops > 0) {
                Text(stringResource(R.string.therapy_export_gaps), color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                periods.forEach { period ->
                    FilterChip(
                        selected = days == period,
                        enabled = !busy,
                        onClick = { selected = period; status = 0 },
                        label = { Text(stringResource(R.string.therapy_export_days, period)) }
                    )
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(
                enabled = !busy,
                onClick = {
                    status = 0
                    exportDays = days
                    try {
                        target.launch("aaps-therapy-" + System.currentTimeMillis() + ".zip")
                    } catch (_: Exception) {
                        status = R.string.therapy_export_failed
                    }
                }
            ) { Text(stringResource(R.string.therapy_export_action)) }
            if (status != 0) Text(stringResource(status), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private suspend fun saveArchive(context: Context, uri: Uri, telemetry: TherapyTelemetry, days: Int) =
    withContext(Dispatchers.IO) {
        require(days in 1..14 && uri.scheme == "content")
        val end = System.currentTimeMillis()
        val file = telemetry.export(end - days * 86_400_000L, end)
        try {
            check(file.length() > 0)
            requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { stream ->
                file.inputStream().use { input -> check(input.copyTo(stream) == file.length()) }
                stream.flush()
            }
        } finally {
            file.delete()
        }
    }
