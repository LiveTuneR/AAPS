package app.aaps.ui.compose.stats

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.aaps.ui.R
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Export all labels for the requested interval, independent of the screen's 96h window and filters. */
suspend fun exportMealReview(
    context: android.content.Context,
    db: app.aaps.core.interfaces.db.PersistenceLayer,
    from: Long,
    to: Long
): String {
    val review = carbReview(
        now = to,
        carbs = db.getCarbsFromTimeNotExpanded(from, ascending = false),
        boluses = db.getBolusesFromTimeToTime(from - BOLUS_MARGIN, to, ascending = true),
        // The manual Lumi archive is opt-in for on-screen review. Use native readings for analysis.
        readings = db.getBgReadingsDataFromTimeToTime(from - 300_000L, to, ascending = true),
        start = from
    )
    return mealCsv(review.events, ReviewNotes.read(context))
}

/** Fixed columns and typed values only. Keep missing samples blank and carry their origin explicitly. */
internal fun mealCsv(rows: List<CarbEntry>, annotations: Map<String, MealTag>) = buildString {
    append("recorded_utc,carbs_g,tag,extended,overlap,incomplete,gap,normal_count_30m_either_side,smb_count_4h")
    for (minutes in 0..240 step 60) append(",mgdl_${minutes}min,source_${minutes}min")
    append("\r\n")
    for (row in rows) {
        append(Instant.ofEpochMilli(row.time)).append(',').append(row.grams)
        append(',').append(row.key?.let(annotations::get) ?: MealTag.UNKNOWN)
        append(',').append(row.extended).append(',').append(row.overlaps)
        append(',').append(row.incomplete).append(',').append(row.gaps)
        append(',').append(row.normalCount).append(',').append(row.smbCount)
        row.glucose.forEachIndexed { index, value ->
            append(',').append(value?.toString().orEmpty()).append(',')
            if (value != null) append(if (index in row.importedHours) "LUMI_ARCHIVE" else "AAPS")
        }
        append("\r\n")
    }
}

@Composable
internal fun MealExport(rows: List<CarbEntry>, notes: Map<String, MealTag>) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Pair<List<CarbEntry>, Map<String, MealTag>>?>(null) }
    var status by remember(rows) { mutableIntStateOf(0) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val snapshot = pending
        if (uri == null || snapshot == null) {
            pending = null
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    require(uri.scheme == "content")
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter(Charsets.UTF_8).use {
                        it.write(mealCsv(snapshot.first, snapshot.second))
                    }
                }
                status = R.string.review_export_done
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status = R.string.review_export_failed
            } finally {
                pending = null
            }
        }
    }
    TextButton(onClick = {
        status = 0
        pending = rows to notes
        try {
            picker.launch("aaps-meals-${System.currentTimeMillis()}.csv")
        } catch (_: Exception) {
            pending = null
            status = R.string.review_export_failed
        }
    }, enabled = pending == null) {
        Text(stringResource(R.string.review_export, rows.size))
    }
    Text(stringResource(if (status == 0) R.string.review_export_hint else status),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
