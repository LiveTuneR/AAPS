package app.aaps.ui.compose.overview

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.DirectionsWalk
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.health.connect.client.records.ExerciseSessionRecord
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
    var expanded by remember { mutableStateOf(false) }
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
            expanded = false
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
    val colors = MaterialTheme.colorScheme
    val accent = if (colors.surface.luminance() < 0.4f) Color(0xff3ce47b) else Color(0xff046a36)
    val action = stringResource(if (needsAccess) R.string.apex_hc_access else R.string.apex_hc_check)
    fun refresh() {
        if (reading != null || owner.lifecycle.currentState != Lifecycle.State.RESUMED) return
        expanded = false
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

    Surface(shape = RoundedCornerShape(8.dp), color = colors.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(
                Modifier.fillMaxWidth()
                    .clickable(enabled = reading == null, role = Role.Button) {
                        if (view == null) refresh() else expanded = !expanded
                    }
                    .heightIn(min = 52.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.DirectionsWalk, null, Modifier.size(21.dp), tint = accent)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    val heading = if (view == null) stringResource(R.string.apex_hc_title)
                        else stringResource(R.string.apex_hc_last, workoutLabel(view.workoutType))
                    Text(heading, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
                    val summary = when {
                        reading != null -> stringResource(R.string.apex_hc_loading)
                        view != null -> {
                            val time = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(view.endMs))
                            val duration = apexElapsed(view.endMs - view.startMs)
                            stringResource(R.string.apex_hc_duration, duration, time)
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
                    Text(summary, fontSize = 11.sp, lineHeight = 14.sp, color = colors.onSurfaceVariant)
                }
                if (view != null) {
                    val checkedAt = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(view.readMs))
                    Text(stringResource(R.string.apex_hc_checked, checkedAt), fontSize = 10.sp, lineHeight = 13.sp,
                        modifier = Modifier.widthIn(max = 78.dp), color = colors.onSurfaceVariant)
                } else if (reading == null) {
                    Text(action, fontSize = 11.sp, lineHeight = 14.sp, color = colors.primary)
                }
                Icon(if (expanded && view != null) Icons.Default.ExpandLess else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    null, Modifier.size(16.dp))
            }
            if (expanded && view != null) {
                Column(Modifier.fillMaxWidth().padding(start = 39.dp, end = 12.dp, bottom = 4.dp)) {
                    val details = mutableListOf(if (view.samsungHealth) "Samsung Health" else "Health Connect")
                    view.steps?.let { details.add(stringResource(R.string.apex_hc_steps, it)) }
                    view.averageBpm?.let { details.add(stringResource(R.string.apex_hc_pulse, it.roundToInt())) }
                    Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = ::refresh) { Text(action) }
                }
            }
        }
    }
}

@Composable
private fun workoutLabel(type: Int?): String = stringResource(when (type) {
    ExerciseSessionRecord.EXERCISE_TYPE_WALKING -> R.string.apex_hc_walk
    ExerciseSessionRecord.EXERCISE_TYPE_RUNNING -> R.string.apex_hc_run
    ExerciseSessionRecord.EXERCISE_TYPE_BIKING -> R.string.apex_hc_bike
    ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER,
    ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL -> R.string.apex_hc_swim
    else -> R.string.apex_hc_workout
})
