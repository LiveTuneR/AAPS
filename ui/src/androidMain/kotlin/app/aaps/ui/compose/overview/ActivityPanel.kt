package app.aaps.ui.compose.overview

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.aaps.ui.R
import app.aaps.core.interfaces.rx.weardata.WearActivityEvidence
import app.aaps.core.interfaces.telemetry.TherapyTelemetryOwner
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
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val background by BackgroundActivity.updates.collectAsStateWithLifecycle()
            val compact = maxWidth.value / LocalDensity.current.fontScale >= 332 &&
                snapshot.access == ActivityAccess.READY && reading == null &&
                background.status == BackgroundActivity.Status.OFF
            Column {
                if (!compact) {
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
                                        val time = activityTime(context, view.endMs)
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
                            val checkedAt = activityTime(context, view.readMs)
                            Text(stringResource(R.string.apex_hc_checked, checkedAt), style = MaterialTheme.typography.bodySmall,
                                color = colors.muted)
                        }
                    }
                }
                ActivityShadowOptions(background, if (compact) ::refresh else null)
            }
        }
    }
}

private fun activityTime(context: android.content.Context, at: Long): String {
    val date = java.util.Date(at)
    val clock = android.text.format.DateFormat.getTimeFormat(context).format(date)
    return if (android.text.format.DateUtils.isToday(at)) clock
    else android.text.format.DateFormat.getDateFormat(context).format(date) + " · " + clock
}

@Composable
private fun ActivityShadowOptions(state: BackgroundActivity.State, refresh: (() -> Unit)?) {
    val context = LocalContext.current.applicationContext
    val preferences = app.aaps.core.ui.compose.LocalPreferences.current
    var show by remember { mutableStateOf(false) }
    val streams = remember { setOf(HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class)) }
    val background = HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND
    val permissions = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        val ok = background in granted && granted.any { it in streams }
        BackgroundActivity.set(preferences, ok, denied = !ok)
    }
    val title = stringResource(R.string.apex_hc_shadow)
    var review by remember { mutableStateOf(false) }
    var marked by remember { mutableStateOf(false) }
    val status = when (state.status) {
        BackgroundActivity.Status.READ -> stringResource(R.string.apex_hc_checked, activityTime(context, state.readAt))
        BackgroundActivity.Status.DENIED -> stringResource(R.string.apex_hc_background_denied)
        BackgroundActivity.Status.WAITING -> stringResource(R.string.apex_hc_waiting)
        BackgroundActivity.Status.ERROR -> stringResource(R.string.apex_hc_error)
        BackgroundActivity.Status.OFF -> stringResource(R.string.apex_hc_off)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (refresh != null) {
            Row(
                Modifier.weight(1.55f).heightIn(min = 50.dp).testTag("apex-activity-refresh")
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.apex_hc_check), onClick = refresh)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                val colors = apexPalette()
                Icon(Icons.Default.DirectionsWalk, null, Modifier.size(21.dp), tint = colors.cyan)
                Column {
                    Text(stringResource(R.string.apex_hc_title), fontSize = 13.sp, lineHeight = 17.sp,
                        fontWeight = FontWeight.SemiBold, color = colors.text)
                    Text(stringResource(R.string.apex_hc_load), fontSize = 12.sp, lineHeight = 15.sp, color = colors.muted)
                }
            }
        }
        val fullStatus = "$title · $status"
        TextButton(onClick = { show = true }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)
            .testTag("apex-activity-settings").semantics { contentDescription = fullStatus }) {
            Text(if (refresh != null) stringResource(R.string.apex_hc_compact, status) else fullStatus,
                style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        if (context is TherapyTelemetryOwner) {
            TextButton(onClick = { review = true }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                .testTag("apex-activity-review")) {
                Text(stringResource(when {
                    marked -> R.string.apex_watch_marked
                    refresh != null -> R.string.apex_watch_compact
                    else -> R.string.apex_watch_review
                }),
                    style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            if (review) ReviewWatchActivity(context, { review = false }) { marked = true }
        }
    }
    LaunchedEffect(marked) { if (marked) { delay(3_000); marked = false } }
    if (show) AlertDialog(
        onDismissRequest = { show = false },
        title = { Text(title) },
        text = { Text(stringResource(R.string.apex_hc_info), Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = {
                show = false
                if (state.enabled) BackgroundActivity.set(preferences, false)
                else try {
                    permissions.launch(streams + background)
                } catch (_: Exception) {
                    BackgroundActivity.set(preferences, false, denied = true)
                }
            }) { Text(stringResource(if (state.enabled) R.string.apex_hc_disable else R.string.apex_hc_enable)) }
        },
        dismissButton = { TextButton(onClick = { show = false }) { Text(stringResource(android.R.string.cancel)) } }
    )
}

@Composable
private fun ReviewWatchActivity(owner: TherapyTelemetryOwner, dismiss: () -> Unit, marked: () -> Unit) {
    val snapshot by WearActivityEvidence.phone.state.collectAsStateWithLifecycle()
    var now by remember(snapshot) { mutableLongStateOf(System.currentTimeMillis()) }
    val fresh = snapshot.fresh(now)
    LaunchedEffect(snapshot, now) {
        val next = listOfNotNull(fresh.step, fresh.heart).minOfOrNull { it.measuredAt + 120_000L }
        if (next != null) {
            delay((next - System.currentTimeMillis()).coerceAtLeast(1L))
            now = System.currentTimeMillis()
        }
    }
    val description = when (fresh.motion) {
        WearActivityEvidence.Motion.STEP -> R.string.apex_watch_step
        WearActivityEvidence.Motion.STEP_AND_PULSE -> R.string.apex_watch_both
        WearActivityEvidence.Motion.PULSE_ONLY -> R.string.apex_watch_pulse
        WearActivityEvidence.Motion.RECOVERY -> R.string.apex_watch_recovery
        WearActivityEvidence.Motion.INSUFFICIENT -> R.string.apex_watch_unknown
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.apex_watch_review)) },
        text = {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                Text(stringResource(description))
                val time = android.text.format.DateFormat.getTimeFormat(LocalContext.current)
                fresh.heart?.let { Text(stringResource(R.string.apex_hc_pulse, it.value.roundToInt()) +
                    " · " + time.format(java.util.Date(it.measuredAt))) }
                fresh.reference?.let { Text(stringResource(R.string.apex_watch_reference, it)) }
                fresh.step?.let { Text(stringResource(R.string.apex_watch_previous, it.value.toInt(),
                    time.format(java.util.Date(it.measuredAt)))) }
                Text(stringResource(R.string.apex_watch_explain), style = MaterialTheme.typography.bodySmall)
                for (choice in WatchActivityJournal.Label.entries) {
                    TextButton(onClick = {
                        WatchActivityJournal.mark(owner.therapyTelemetry, choice)
                        marked()
                        dismiss()
                    }) {
                        Text(stringResource(when (choice) {
                            WatchActivityJournal.Label.MISSED -> R.string.apex_watch_missed
                            WatchActivityJournal.Label.FALSE_POSITIVE -> R.string.apex_watch_false
                            WatchActivityJournal.Label.CONFIRMED -> R.string.apex_watch_confirmed
                        }))
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } })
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
