package app.aaps.ui.compose.foodManagement

import android.content.Context
import android.util.AtomicFile
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.aaps.ui.R
import app.aaps.ui.compose.stats.replaceReview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Private, optional review log. Deliberately separate from food intake and treatment records. */
internal object MealPhotoHistory {
    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "meal-reviews.json"))
    private fun read(file: AtomicFile): JSONArray = try {
        JSONArray(file.readFully().decodeToString())
    } catch (_: java.io.FileNotFoundException) { JSONArray() }

    internal fun add(rows: JSONArray, range: MealRange, draft: PortionDraft, now: Long): JSONArray {
        val result = JSONArray().put(JSONObject().put("time", now).put("low", range.low)
            .put("high", range.high).put("chosen", draft.grams).put("mass", draft.size))
        for (i in 0 until minOf(rows.length(), 19)) result.put(rows.getJSONObject(i))
        return result
    }

    @Synchronized fun append(context: Context, range: MealRange, draft: PortionDraft): Boolean = try {
        val f = file(context)
        val rows = add(read(f), range, draft, System.currentTimeMillis())
        f.replaceReview { stream -> stream.write(rows.toString().encodeToByteArray()) }
        true
    } catch (_: Exception) { false }

    @Synchronized fun list(context: Context, clear: Boolean): List<JSONObject>? = try {
        val file = file(context)
        if (clear) file.delete()
        val rows = read(file)
        List(minOf(20, rows.length())) { rows.getJSONObject(it) }
    } catch (_: Exception) { null }
}

@Composable
internal fun HistoryButton() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    fun refresh(clear: Boolean) {
        scope.launch {
            entries = withContext(Dispatchers.IO) { MealPhotoHistory.list(context, clear) }
            error = entries == null || (clear && entries?.isNotEmpty() == true)
            clearing = false
        }
    }
    TextButton(onClick = { if (entries == null) refresh(false) else { entries = null; clearing = false } }) {
        Text(stringResource(R.string.meal_photo_history))
    }
    if (error) Text(stringResource(R.string.meal_photo_storage))
    entries?.let { rows ->
        if (rows.isEmpty()) Text(stringResource(R.string.meal_photo_empty))
        else {
            val clock = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            rows.forEach { row ->
                Text(stringResource(R.string.meal_photo_row, clock.format(Date(row.optLong("time"))),
                    row.optString("mass"), row.optInt("low"), row.optInt("high"), row.optInt("chosen")))
            }
            TextButton(onClick = { if (clearing) refresh(true) else clearing = true }) {
                Text(stringResource(if (clearing) R.string.meal_photo_confirm_clear else R.string.meal_photo_clear))
            }
        }
    }
}
