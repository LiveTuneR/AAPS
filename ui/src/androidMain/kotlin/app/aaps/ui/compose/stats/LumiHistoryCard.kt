package app.aaps.ui.compose.stats

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.GV
import app.aaps.core.ui.compose.AapsCard
import app.aaps.ui.R
import app.aaps.ui.compose.stats.viewmodels.StatsViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.roundToInt

private const val PACKAGE = "com.microtech.aidexx.lumi.mmoll"
private const val EXPORT_ACTIVITY = "com.microtechmd.cgms.HistoryExportActivity"
private const val CERT = "1e08a903aef9c3a721510b64ec764d01d3d094eb954161b62544ea8f187b5953"
private const val DAY = 86_400_000L

@Suppress("DEPRECATION")
private fun trustedExporter(context: Context): Boolean = runCatching {
    val info = context.packageManager.getPackageInfo(PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES)
    val signing = requireNotNull(info.signingInfo)
    val signer = requireNotNull(signing.apkContentsSigners.singleOrNull())
    val hex = MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString("") { "%02x".format(it) }
    info.longVersionCode >= 2412 && !signing.hasMultipleSigners() && hex == CERT
}.getOrDefault(false)

internal data class LumiRequest(val start: Long, val end: Long, val nonce: String) {
    fun accept(version: Int, from: Long, until: Long, token: String?, times: LongArray, values: DoubleArray, now: Long): List<LumiPoint> {
        require(version == 1 && start == from && end == until && nonce.isNotBlank() && token == nonce)
        require(now >= end && now - end <= 30 * 60_000L)
        return HistoryArchive.validate(start, end, times, values)
    }
}

private data class LumiPreview(val request: LumiRequest, val points: List<LumiPoint>, val plan: LumiPlan)

@Composable
internal fun LumiHistoryCard(vm: StatsViewModel) {
    val context = LocalContext.current.applicationContext
    if (context.packageName != "info.nightscout.androidaps") return
    val scope = rememberCoroutineScope()
    var open by rememberSaveable { mutableStateOf(false) }
    var nonce by rememberSaveable { mutableStateOf("") }
    var end by rememberSaveable { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableIntStateOf(0) }
    var count by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf<LumiPreview?>(null) }
    var askClear by remember { mutableStateOf(false) }
    val revision by HistoryArchive.revision.collectAsState()
    fun request() = LumiRequest(end - HistoryArchive.WEEK + 600_000L, end, nonce)
    suspend fun buildPlan(req: LumiRequest, points: List<LumiPoint>): LumiPlan {
        val native = vm.persistenceLayer.getRecordedMinutesForReview(req.start, req.end - 1)
        return HistoryArchive.plan(native, points)
    }
    fun work(action: suspend () -> Unit) {
        busy = true
        status = 0
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = R.string.lumi_read_error
            } finally {
                busy = false
            }
        }
    }
    val receiver = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val req = request()
        nonce = ""
        val intent = result.data
        if (result.resultCode != Activity.RESULT_OK || intent == null) {
            status = when (runCatching { intent?.getStringExtra("errorCode") }.getOrNull()) {
                "BUSY" -> R.string.lumi_busy
                "EMPTY" -> R.string.lumi_empty
                "AMBIGUOUS" -> R.string.lumi_ambiguous
                "NO_SENSOR" -> R.string.lumi_no_sensor
                "UNSUPPORTED" -> R.string.lumi_install
                else -> R.string.lumi_cancelled
            }
        } else work {
            val resultPreview = withContext(Dispatchers.IO) {
                check(trustedExporter(context))
                val points = req.accept(
                    intent.getIntExtra("version", 0), intent.getLongExtra("startMs", 0), intent.getLongExtra("endMs", 0),
                    intent.getStringExtra("nonce"), requireNotNull(intent.getLongArrayExtra("times")),
                    requireNotNull(intent.getDoubleArrayExtra("mgdl")), vm.dateUtil.now()
                )
                LumiPreview(req, points, buildPlan(req, points))
            }
            preview = resultPreview
        }
    }

    AapsCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.lumi_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.lumi_subtitle), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FilledTonalButton(onClick = { open = !open }, enabled = !busy && nonce.isEmpty()) {
                Text(stringResource(if (open) R.string.lumi_close else R.string.lumi_open))
            }
            if (open) {
                Text(stringResource(R.string.lumi_note), style = MaterialTheme.typography.bodyMedium)
                val pending = preview
                if (pending == null) {
                    Button(onClick = {
                        if (!trustedExporter(context)) {
                            status = R.string.lumi_install
                        } else {
                            status = 0
                            nonce = UUID.randomUUID().toString()
                            end = vm.dateUtil.now() - 300_000L
                            val req = request()
                            try {
                                receiver.launch(Intent().setClassName(PACKAGE, EXPORT_ACTIVITY)
                                    .putExtra("version", 1).putExtra("nonce", req.nonce)
                                    .putExtra("startMs", req.start).putExtra("endMs", req.end))
                            } catch (_: Exception) {
                                nonce = ""
                                status = R.string.lumi_install
                            }
                        }
                    }, enabled = !busy && nonce.isEmpty()) { Text(stringResource(R.string.lumi_request)) }
                } else {
                    val plan = pending.plan
                    Text(stringResource(R.string.lumi_summary, plan.received, plan.matched, plan.conflicts), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.lumi_available, plan.accepted, plan.gaps.size), style = MaterialTheme.typography.titleLarge)
                    if (plan.accepted == 0) Text(stringResource(R.string.lumi_no_matches))
                    else {
                        val sorted = remember(plan) { plan.gaps.sortedByDescending { it.minutesMissing } }
                        var all by remember(plan) { mutableStateOf(false) }
                        sorted.take(if (all) sorted.size else 5).forEach { gap ->
                            Text(stringResource(R.string.lumi_range, vm.dateUtil.dateAndTimeString(gap.points.first().time),
                                vm.dateUtil.dateAndTimeString(gap.points.last().time), gap.points.size, gap.minutesMissing))
                        }
                        if (sorted.size > 5) TextButton(onClick = { all = !all }) {
                            Text(stringResource(if (all) R.string.lumi_collapse else R.string.lumi_all))
                        }
                        Button(onClick = {
                            work {
                                count = withContext(Dispatchers.IO) {
                                    check(vm.dateUtil.now() - pending.request.end in 0L..30 * 60_000L)
                                    val fresh = buildPlan(pending.request, pending.points)
                                    check(fresh == pending.plan)
                                    HistoryArchive.save(context, fresh)
                                }
                                preview = null
                                status = R.string.lumi_success
                            }
                        }, enabled = !busy) { Text(stringResource(R.string.lumi_save)) }
                    }
                    TextButton(onClick = { preview = null }, enabled = !busy) { Text(stringResource(R.string.lumi_discard)) }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (status != 0) Text(stringResource(status, count), style = MaterialTheme.typography.bodyMedium)
                key(revision) { LumiArchiveChart(vm, context) }
                TextButton(onClick = { askClear = true }, enabled = !busy && nonce.isEmpty()) {
                    Text(stringResource(R.string.lumi_delete))
                }
            }
        }
    }
    if (askClear) AlertDialog(
        onDismissRequest = { askClear = false },
        title = { Text(stringResource(R.string.lumi_delete)) },
        text = { Text(stringResource(R.string.lumi_delete_note)) },
        confirmButton = {
            TextButton(onClick = {
                askClear = false
                preview = null
                work {
                    withContext(Dispatchers.IO) { HistoryArchive.clear(context) }
                    status = R.string.lumi_removed
                }
            }) { Text(stringResource(R.string.lumi_delete)) }
        },
        dismissButton = { TextButton(onClick = { askClear = false }) { Text(stringResource(R.string.lumi_discard)) } }
    )
}

@Composable
private fun LumiArchiveChart(vm: StatsViewModel, context: Context) {
    var day by rememberSaveable { mutableIntStateOf(0) }
    val now = remember { vm.dateUtil.now() }
    val to = now - day * DAY
    val from = to - DAY + 1
    var rows by remember(day) { mutableStateOf<List<GV>?>(null) }
    var failed by remember(day) { mutableStateOf(false) }
    LaunchedEffect(day) {
        try {
            rows = withContext(Dispatchers.IO) {
                val native = vm.persistenceLayer.getRecordedMinutesForReview(from - DAY, to + DAY)
                HistoryArchive.forReview(context, native, from, to)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    HorizontalDivider()
    Text(vm.dateUtil.dateAndTimeRangeString(from, to), style = MaterialTheme.typography.titleSmall)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { day++ }, enabled = day < 13) { Text(stringResource(R.string.lumi_earlier)) }
        TextButton(onClick = { day-- }, enabled = day > 0) { Text(stringResource(R.string.lumi_later)) }
    }
    val data = rows
    when {
        failed -> Text(stringResource(R.string.lumi_read_error))
        data == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        data.isEmpty() -> Text(stringResource(R.string.lumi_empty))
        else -> {
            val fromLumi = data.count(HistoryArchive::isRecovered)
            val color = MaterialTheme.colorScheme
            val ceiling = remember(data) { graphCeiling(data.map { it.value }) + 10.0 }
            var selected by remember(data) { mutableIntStateOf(data.lastIndex) }
            val row = data[selected]
            Text(stringResource(R.string.lumi_legend, data.size - fromLumi, fromLumi,
                vm.profileUtil.fromMgdlToStringWithUnits(70.0), vm.profileUtil.fromMgdlToStringWithUnits(180.0)), style = MaterialTheme.typography.bodySmall)
            Canvas(Modifier.fillMaxWidth().height(152.dp).pointerInput(data, from) {
                detectTapGestures { tap ->
                    val target = from + (DAY * (tap.x.toDouble() / size.width.coerceAtLeast(1))).toLong()
                    selected = data.indices.minBy { kotlin.math.abs(data[it].timestamp - target) }
                }
            }) {
                fun x(t: Long) = ((t - from).toFloat() / DAY * size.width)
                fun y(value: Double) = size.height - (value / ceiling * size.height).toFloat()
                for (line in listOf(70.0, 180.0)) drawLine(color.outlineVariant, Offset(0f, y(line)), Offset(size.width, y(line)))
                val cursor = x(row.timestamp)
                drawLine(color.onSurfaceVariant, Offset(cursor, 0f), Offset(cursor, size.height), 1.dp.toPx())
                for (sample in data) {
                    val point = Offset(x(sample.timestamp), y(sample.value))
                    if (HistoryArchive.isRecovered(sample)) {
                        drawCircle(color.tertiary, 2.4.dp.toPx(), point, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
                    } else drawCircle(color.primary, 1.6.dp.toPx(), point)
                }
                drawCircle(color.onSurface, 5.dp.toPx(), Offset(cursor, y(row.value)), style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (hour in listOf(0, 6, 12, 18, 24)) {
                    Text(vm.dateUtil.timeString(from + hour * 3_600_000L), style = MaterialTheme.typography.labelSmall,
                        color = color.onSurfaceVariant)
                }
            }
            if (data.size > 1) Slider(value = selected.toFloat(), onValueChange = { selected = it.roundToInt().coerceIn(data.indices) },
                valueRange = 0f..data.lastIndex.toFloat())
            Text(stringResource(if (HistoryArchive.isRecovered(row)) R.string.lumi_sample else R.string.lumi_native,
                vm.dateUtil.dateAndTimeString(row.timestamp), vm.profileUtil.fromMgdlToStringWithUnits(row.value)))
        }
    }
}
