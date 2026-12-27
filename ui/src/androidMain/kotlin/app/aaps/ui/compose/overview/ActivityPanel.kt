package app.aaps.ui.compose.overview

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.aaps.ui.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

@Composable
internal actual fun ActivityPanel() {
    if (Build.VERSION.SDK_INT < 28) {
        Text(stringResource(R.string.apex_hc_unavailable), style = MaterialTheme.typography.bodySmall)
        return
    }
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val repo = remember(context) { ActivityContextRepository(context) }
    var snapshot by remember { mutableStateOf(ActivitySnapshot(ActivityAccess.READY)) }
    var reading by remember { mutableStateOf<Job?>(null) }
    val permissions = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { granted ->
        snapshot = ActivitySnapshot(
            if (granted.containsAll(repo.permissions)) ActivityAccess.READY else ActivityAccess.PERMISSION_REQUIRED
        )
    }

    // Leaving the foreground drops all metrics. Returning never triggers another read.
    DisposableEffect(owner) {
        fun reset() {
            reading?.cancel()
            reading = null
            snapshot = ActivitySnapshot(ActivityAccess.READY)
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) reset()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            reset()
        }
    }

    LaunchedEffect(snapshot) {
        val result = snapshot.exercise ?: return@LaunchedEffect
        delay((result.expiresMs - System.currentTimeMillis()).coerceAtLeast(0))
        snapshot = ActivitySnapshot(ActivityAccess.EXPIRED)
    }

    val view = snapshot.visibleAt(System.currentTimeMillis())
    val needsAccess = snapshot.access == ActivityAccess.PERMISSION_REQUIRED
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            Text(stringResource(R.string.apex_hc_title), style = MaterialTheme.typography.labelLarge)
            val summary = when {
                reading != null -> stringResource(R.string.apex_hc_loading)
                view != null -> {
                    val time = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(view.endMs))
                    val duration = (view.endMs - view.startMs) / 60_000L
                    val parts = mutableListOf(stringResource(R.string.apex_hc_duration, duration, time))
                    view.steps?.let { parts.add(stringResource(R.string.apex_hc_steps, it)) }
                    view.averageBpm?.let { parts.add(stringResource(R.string.apex_hc_pulse, it.roundToInt())) }
                    parts.joinToString(" · ")
                }
                else -> stringResource(when (snapshot.access) {
                    ActivityAccess.PERMISSION_REQUIRED -> R.string.apex_hc_denied
                    ActivityAccess.UNAVAILABLE -> R.string.apex_hc_unavailable
                    ActivityAccess.NO_DATA -> R.string.apex_hc_none
                    ActivityAccess.ERROR -> R.string.apex_hc_error
                    ActivityAccess.READY -> R.string.apex_hc_ready
                    else -> R.string.apex_hc_expired
                })
            }
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(
            enabled = reading == null,
            onClick = {
                if (owner.lifecycle.currentState != Lifecycle.State.RESUMED) return@TextButton
                snapshot = ActivitySnapshot(ActivityAccess.READY)
                if (needsAccess) {
                    try {
                        permissions.launch(repo.permissions)
                    } catch (_: Exception) {
                        snapshot = ActivitySnapshot(ActivityAccess.UNAVAILABLE)
                    }
                } else {
                    reading = scope.launch {
                        val fresh = withTimeoutOrNull(12_000) { repo.read() } ?: ActivitySnapshot(ActivityAccess.ERROR)
                        ensureActive()
                        if (owner.lifecycle.currentState == Lifecycle.State.RESUMED) snapshot = fresh
                        reading = null
                    }
                }
            }
        ) {
            Text(stringResource(if (needsAccess) R.string.apex_hc_access else R.string.apex_hc_check))
        }
    }
}
