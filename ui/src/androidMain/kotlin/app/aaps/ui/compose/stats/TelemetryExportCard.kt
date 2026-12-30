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
import app.aaps.core.interfaces.telemetry.TherapyTelemetryOwner
import app.aaps.core.ui.compose.AapsCard
import app.aaps.ui.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun TelemetryExportCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val owner = context as? TherapyTelemetryOwner ?: return
    val telemetry = owner.therapyTelemetry
    val health by telemetry.health.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    var exportDays by rememberSaveable { mutableIntStateOf(0) }
    var details by rememberSaveable { mutableStateOf(false) }
    var cadence by rememberSaveable { mutableIntStateOf(0) }
    var exportCadence by rememberSaveable { mutableIntStateOf(0) }
    var retention by remember(health.retentionDays) { mutableIntStateOf(health.retentionDays) }
    var status by remember { mutableIntStateOf(0) }
    val periods = listOf(1, 7, health.retentionDays).filter { it <= health.retentionDays }.distinct()
    val days = selected.takeIf { it in 1..health.retentionDays } ?: minOf(7, health.retentionDays)
    val target = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                status = if (saveArchive(context, uri, owner, exportDays, exportCadence)) R.string.therapy_export_done
                         else R.string.therapy_export_partial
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
            if (health.storagePressure || health.lastErrorType != null || health.writerDrops > 0 || health.corruptedRecords > 0) {
                Text(stringResource(R.string.therapy_export_gaps), color = MaterialTheme.colorScheme.error)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                periods.forEach { period ->
                    FilterChip(
                        selected = days == period,
                        enabled = !busy,
                        onClick = { selected = period; status = 0 },
                        label = { Text(stringResource(R.string.therapy_export_days, period)) }
                    )
                }
                TextButton(onClick = { details = !details }) {
                    Text(stringResource(if (details) R.string.therapy_less else R.string.therapy_more))
                }
            }
            if (details) {
                Text(stringResource(R.string.therapy_storage, health.bytesOnDisk / 1024, health.writerDrops, health.corruptedRecords),
                    style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.therapy_keep, retention))
                Slider(value = retention.toFloat(), onValueChange = { retention = it.roundToInt() },
                    onValueChangeFinished = { telemetry.setRetentionDays(retention) },
                    enabled = !busy, valueRange = 4f..14f, steps = 9)
                Text(stringResource(R.string.therapy_report_length, days))
                Slider(value = days.toFloat(), onValueChange = { selected = it.roundToInt() },
                    enabled = !busy, valueRange = 1f..health.retentionDays.toFloat(), steps = health.retentionDays - 2)
                Text(stringResource(R.string.therapy_gap_note), style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (minute in listOf(0, 1, 2, 5)) FilterChip(
                        selected = cadence == minute, enabled = !busy,
                        onClick = { cadence = minute },
                        label = { Text(if (minute == 0) stringResource(R.string.therapy_auto) else stringResource(R.string.therapy_interval, minute)) }
                    )
                }
            } else if (days !in periods || cadence != 0) {
                Text(stringResource(R.string.therapy_report_length, days) + " · " +
                    if (cadence == 0) stringResource(R.string.therapy_auto) else stringResource(R.string.therapy_interval, cadence))
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(
                enabled = !busy,
                onClick = {
                    status = 0
                    exportDays = days
                    exportCadence = cadence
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

private suspend fun saveArchive(context: Context, uri: Uri, owner: TherapyTelemetryOwner, days: Int, cadence: Int) =
    withContext(Dispatchers.IO) {
        require(days in 1..14 && uri.scheme == "content")
        val end = System.currentTimeMillis()
        val start = end - days * 86_400_000L
        val review = owner.reviewFiles(start, end)
        val file = owner.therapyTelemetry.export(start, end, cadence.takeIf { it in listOf(1, 2, 5) }?.times(60_000L), review)
        try {
            check(file.length() > 0)
            requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { stream ->
                file.inputStream().use { input -> check(input.copyTo(stream) == file.length()) }
                stream.flush()
            }
        } finally {
            file.delete()
        }
        !review.missingMeals && !review.missingApex
    }

@Composable
internal actual fun PlatformDiagnosticExport() = TelemetryExportCard(Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
