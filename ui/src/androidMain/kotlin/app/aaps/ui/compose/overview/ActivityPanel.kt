package app.aaps.ui.compose.overview

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.DirectionsWalk
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    val colors = apexPalette()
    val accent = if (view == null) colors.muted else colors.cyan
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

    Surface(shape = RoundedCornerShape(14.dp), color = colors.panel, contentColor = colors.text,
        modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val detailAction = stringResource(if (expanded) R.string.apex_hc_hide else R.string.apex_hc_show)
                Row(
                    Modifier.weight(1f)
                        .clickable(enabled = reading == null, role = Role.Button,
                            onClickLabel = if (view == null) action else detailAction) {
                            if (view == null) refresh() else expanded = !expanded
                        }
                        .heightIn(min = 50.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(30.dp).background(accent.copy(alpha = 0.11f), RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.DirectionsWalk, null, Modifier.size(20.dp), tint = accent)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        val heading = if (view == null) stringResource(R.string.apex_hc_title)
                            else stringResource(R.string.apex_hc_last, workoutLabel(view.workoutType))
                        Text(heading, fontSize = 13.sp, lineHeight = 17.sp, letterSpacing = 0.sp,
                            fontWeight = FontWeight.SemiBold, color = colors.text)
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
                        Text(summary, fontSize = 12.sp, lineHeight = 15.sp, letterSpacing = 0.sp, color = colors.muted)
                    }
                    if (view != null) {
                        Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.muted)
                    }
                }
                IconButton(
                    onClick = ::refresh, enabled = reading == null,
                    modifier = Modifier.size(48.dp).semantics {
                        contentDescription = action
                    }
                ) {
                    Box(Modifier.size(34.dp).background(colors.cyan.copy(alpha = 0.13f), CircleShape),
                        contentAlignment = Alignment.Center) {
                        if (reading != null) CircularProgressIndicator(Modifier.size(18.dp), color = colors.cyan, strokeWidth = 2.dp)
                        else Icon(if (needsAccess) Icons.Default.LockOpen else Icons.Default.Refresh,
                            null, Modifier.size(20.dp), tint = colors.cyan)
                    }
                }
            }
            if (expanded && view != null) {
                Column(Modifier.fillMaxWidth().padding(start = 49.dp, end = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val details = mutableListOf(if (view.samsungHealth) "Samsung Health" else "Health Connect")
                    view.steps?.let { details.add(stringResource(R.string.apex_hc_steps, it)) }
                    view.averageBpm?.let { details.add(stringResource(R.string.apex_hc_pulse, it.roundToInt())) }
                    Text(details.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = colors.text)
                    val checkedAt = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(view.readMs))
                    Text(stringResource(R.string.apex_hc_checked, checkedAt), style = MaterialTheme.typography.bodySmall,
                        color = colors.muted)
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
