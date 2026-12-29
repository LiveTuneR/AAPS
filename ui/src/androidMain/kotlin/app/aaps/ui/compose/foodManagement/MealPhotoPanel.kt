package app.aaps.ui.compose.foodManagement

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.aaps.ui.R
import kotlinx.coroutines.*

@Composable
internal fun MealPhotoPanel(current: Int?, limit: Int?, back: () -> Unit, onDraft: (PortionDraft) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var reading by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var storageError by remember { mutableStateOf(false) }
    var jpeg by remember { mutableStateOf<ByteArray?>(null) }
    var service by remember { mutableStateOf<MealService?>(null) }
    var custom by remember { mutableStateOf("") }
    val endpoint = service?.endpoint ?: custom
    var key by remember(service, endpoint) { mutableStateOf("") }
    var model by remember(service) { mutableStateOf("") }
    var hint by remember { mutableStateOf("") }
    var range by remember(jpeg, endpoint, model, hint, key) { mutableStateOf<MealRange?>(null) }
    var issue by remember(jpeg, service, endpoint, model, hint, key) { mutableStateOf<MealIssue?>(null) }
    var hasEstimate by remember(jpeg, service, endpoint, model, key) { mutableStateOf(false) }
    val ready = !sending && !reading && !saving
    val small = MaterialTheme.typography.bodySmall
    val host = photoEndpoint(endpoint)
    val image = jpeg
    TextButton(onClick = back, enabled = !reading && !saving, modifier = Modifier.testTag("meal-photo-back")) {
        Text(stringResource(R.string.meal_photo_back))
    }
    Text(stringResource(R.string.meal_photo_privacy), style = small)
    MealImageInput(ready, {
        reading = it
        if (it) { jpeg = null; hint = "" }
    }, ::encodeMealPhoto) {
        jpeg = it
        issue = if (it == null) MealIssue.INVALID else null
    }
    if (image != null) {
        val preview = remember(image) { BitmapFactory.decodeByteArray(image, 0, image.size)?.asImageBitmap() }
        if (preview != null) Image(preview, stringResource(R.string.meal_photo_title),
            modifier = Modifier.fillMaxWidth().height(170.dp))
        MealField(hint, R.string.meal_photo_hint, ready) { hint = it.take(250) }
        Text(stringResource(R.string.meal_photo_service), style = small)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (MealService.entries + listOf(null)).forEach { option ->
                FilterChip(
                    selected = service == option,
                    onClick = { service = option },
                    enabled = ready,
                    label = { Text(option?.label ?: stringResource(R.string.meal_photo_custom)) },
                    modifier = Modifier.testTag("meal-provider-${option?.name ?: "custom"}")
                )
            }
        }
        if (service == null) MealField(custom, R.string.meal_photo_url, ready, KeyboardType.Uri) { custom = it.trim().take(384) }
        MealField(model, R.string.meal_photo_model, ready) { model = it.trim().take(120) }
        MealField(key, R.string.meal_photo_token, ready, KeyboardType.Password) { key = it.trim().take(512) }
        if (host == null && endpoint.isNotBlank())
            Text(stringResource(R.string.meal_photo_invalid), color = MaterialTheme.colorScheme.error)
        if (host != null) {
            var consent by remember(service, endpoint, model, image, key, hint) { mutableStateOf(false) }
            CheckMeal(stringResource(R.string.meal_photo_consent, host), consent, ready) { consent = it }
            Button(enabled = ready && mealServiceReady(endpoint, model, key) && consent && preview != null, onClick = {
                if (!sending && consent) {
                    sending = true
                    consent = false
                    issue = null
                    range = null
                    scope.launch {
                        try {
                            var problem = MealIssue.INVALID
                            range = estimateMeal(endpoint, model, key, image, hint) { problem = it }
                            if (range == null) issue = problem else hasEstimate = true
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { issue = MealIssue.CONNECTION }
                        finally { sending = false }
                    }
                }
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(if (hasEstimate) R.string.meal_photo_refine else R.string.meal_photo_send))
            }
        }
        if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    issue?.let {
        Text(stringResource(when (it) {
            MealIssue.ACCESS -> R.string.meal_photo_access
            MealIssue.LIMIT -> R.string.meal_photo_limit
            MealIssue.MODEL -> R.string.meal_photo_bad_model
            MealIssue.CONNECTION -> R.string.meal_photo_connection
            MealIssue.INVALID -> R.string.meal_photo_failed
        }), color = MaterialTheme.colorScheme.error)
    }
    range?.let { estimate ->
        HorizontalDivider()
        Text(estimate.name, style = MaterialTheme.typography.titleMedium)
        Text("${service?.label ?: host} · $model", style = small)
        Text(stringResource(R.string.meal_photo_range, estimate.low, estimate.high), style = MaterialTheme.typography.titleLarge)
        if (estimate.uncertain) Text(stringResource(R.string.meal_photo_uncertain), color = MaterialTheme.colorScheme.error)
        Text(stringResource(R.string.meal_photo_review), style = small)
        var name by remember(estimate) { mutableStateOf(estimate.name) }
        var grams by remember(estimate) { mutableStateOf("") }
        var size by remember(estimate) { mutableStateOf("") }
        var checked by remember(estimate, name, size, grams, current, limit) { mutableStateOf(false) }
        var keep by remember { mutableStateOf(false) }
        val allowed = ready
        MealField(name, R.string.meal_photo_name, allowed) { name = it.take(80) }
        MealField(size, R.string.meal_photo_size, allowed, KeyboardType.Decimal) { size = it }
        MealField(grams, R.string.meal_photo_chosen, allowed, KeyboardType.Number) { grams = it }
        val draft = reviewedMeal(name, size, grams, checked, current, limit)
        val latestDraft by rememberUpdatedState(draft)
        CheckMeal(stringResource(R.string.meal_photo_check), checked, allowed) { checked = it }
        CheckMeal(stringResource(R.string.meal_photo_keep), keep, allowed) { keep = it }
        if (checked && draft == null) Text(stringResource(R.string.meal_photo_wrong), color = MaterialTheme.colorScheme.error)
        if (storageError) Text(stringResource(R.string.meal_photo_storage), color = MaterialTheme.colorScheme.error)
        Button(onClick = {
            if (draft != null && !saving && checked) {
                if (!keep) onDraft(draft)
                else {
                    saving = true
                    storageError = false
                    scope.launch {
                        try {
                            val saved = withContext(Dispatchers.IO) { MealPhotoHistory.append(context, estimate, draft) }
                            if (!saved) storageError = true
                            else if (latestDraft == draft) onDraft(draft)
                        } finally { saving = false }
                    }
                }
            }
        }, enabled = draft != null && allowed, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("photo-confirm")) {
            Text(if (current != null && draft != null) stringResource(R.string.meal_photo_replace, current, draft.grams)
                else stringResource(R.string.meal_photo_draft))
        }
    }
    HistoryButton()
}

@Composable
private fun CheckMeal(text: String, checked: Boolean, enabled: Boolean, onCheck: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled, role = Role.Checkbox,
        onValueChange = onCheck), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, null, enabled = enabled)
        Spacer(Modifier.width(10.dp))
        Text(text)
    }
}

@Composable
private fun MealField(text: String, label: Int, enabled: Boolean, type: KeyboardType = KeyboardType.Text,
                      change: (String) -> Unit) {
    OutlinedTextField(text, change, modifier = Modifier.fillMaxWidth(), enabled = enabled,
        label = { Text(stringResource(label)) }, singleLine = true,
        visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = type, autoCorrectEnabled = false))
}
