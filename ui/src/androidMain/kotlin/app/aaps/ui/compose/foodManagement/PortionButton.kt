package app.aaps.ui.compose.foodManagement

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings as S
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.*

@Composable
internal actual fun PortionButton(current: Int?, limit: Int?, onDraft: (PortionDraft) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().testTag("portion-open")) {
        Icon(Icons.Default.QrCodeScanner, null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(S.apex9_food_open))
    }
    if (open) Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.padding(12.dp).widthIn(max = 520.dp).imePadding(), shape = MaterialTheme.shapes.extraLarge) {
            PortionPanel(current, limit, { open = false }, { open = false; onDraft(it) })
        }
    }
}

private suspend fun loadPackage(code: String): LabelResult = withContext(Dispatchers.IO) {
    try {
        val client = HttpClient(OkHttp) {
            followRedirects = false
            install(HttpTimeout) { requestTimeoutMillis = 10000; connectTimeoutMillis = 5000 }
        }
        try { lookupLabel(client, code) } finally { client.close() }
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { LabelResult.Unavailable }
}

private val ingredientSaver = listSaver<List<PortionEntry>, Any>(
    save = { items -> items.flatMap { listOf(it.name, it.size, it.density, it.unit.name) } },
    restore = { items -> items.chunked(4).map { PortionEntry(it[0] as String, it[1] as Int, it[2] as Int, LabelUnit.valueOf(it[3] as String)) } }
)

@Composable
private fun field(text: String, title: String, tag: String, enabled: Boolean,
                  type: KeyboardType = KeyboardType.Decimal, onChange: (String) -> Unit) {
    OutlinedTextField(text, onChange, modifier = Modifier.fillMaxWidth().testTag("portion-$tag"),
        label = { Text(title) }, enabled = enabled, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = type))
}

@Composable
private fun LabelUnit.shortName() = stringResource(if (this == LabelUnit.GRAM) S.apex9_food_g else S.apex9_food_ml)

@Composable
internal fun PortionPanel(
    current: Int?, limit: Int?, close: () -> Unit, onDraft: (PortionDraft) -> Unit,
    search: suspend (String) -> LabelResult = ::loadPackage
) {
    val scope = rememberCoroutineScope()
    var looking by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var photo by rememberSaveable { mutableStateOf(false) }
    val ready = !looking && !scanning
    var code by rememberSaveable { mutableStateOf("") }
    var result by remember { mutableStateOf<LabelResult?>(null) }
    var scanFailed by remember { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var size by rememberSaveable { mutableStateOf("") }
    var density by rememberSaveable { mutableStateOf("") }
    var unit by rememberSaveable { mutableStateOf<LabelUnit?>(null) }
    var recipe by rememberSaveable { mutableStateOf("") }
    var cooked by rememberSaveable { mutableStateOf("") }
    var serving by rememberSaveable { mutableStateOf("") }
    var parts by rememberSaveable(stateSaver = ingredientSaver) { mutableStateOf(emptyList<PortionEntry>()) }
    val active = portionEntry(name, size, density, unit)
    val draft = active?.let { portionDraft(parts + it, recipe, cooked, serving) }
    var checked by remember(code, name, size, density, unit, parts, recipe, cooked, serving, current, limit, ready) { mutableStateOf(false) }

    fun clearItem(next: String) {
        code = next
        result = null
        scanFailed = false
        name = ""
        size = ""
        density = ""
        unit = null
        checked = false
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (photo) androidx.compose.ui.res.stringResource(app.aaps.ui.R.string.meal_photo_title)
                else stringResource(S.apex9_food_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = close) { Icon(Icons.Default.Close, stringResource(S.apex9_food_close)) }
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) content@ {
            val small = MaterialTheme.typography.bodySmall
            val sub = MaterialTheme.colorScheme.onSurfaceVariant
            val error = MaterialTheme.colorScheme.error
            if (photo) {
                MealPhotoPanel(current, limit, back = { photo = false }, onDraft = onDraft)
                return@content
            }
            if (parts.isEmpty()) OutlinedButton(
                enabled = ready,
                onClick = { checked = false; photo = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("portion-photo")
            ) { Text(androidx.compose.ui.res.stringResource(app.aaps.ui.R.string.meal_photo_title)) }
            parts.forEachIndexed { index, item ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(S.apex9_food_part, index+1, item.name, printHundredths(item.size.toLong()),
                        item.unit.shortName(), printHundredths(item.density.toLong())), Modifier.weight(1f))
                    IconButton(enabled = ready, onClick = { parts = parts.filterIndexed { i, _ -> i != index } }) {
                        Icon(Icons.Default.Close, stringResource(S.apex9_food_remove, index+1))
                    }
                }
            }
            if (parts.isNotEmpty()) {
                TextButton(enabled = ready, onClick = {
                    val previous = parts.last()
                    parts = parts.dropLast(1)
                    clearItem("")
                    name = previous.name
                    size = printHundredths(previous.size.toLong())
                    density = printHundredths(previous.density.toLong())
                    unit = previous.unit
                }) { Text(stringResource(S.apex9_food_undo)) }
            }
            Text(stringResource(S.apex9_food_optional), style = small, color = sub)
            BarcodeInput(!looking, { scanning = it }) {
                clearItem(it.orEmpty())
                scanFailed = it == null
            }
            if (scanFailed) Text(stringResource(S.apex9_food_bad_scan), color = error)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    field(code, stringResource(S.apex9_food_barcode), "barcode", ready, KeyboardType.Number) {
                        clearItem(it.trim())
                    }
                }
                OutlinedButton(enabled = ready && validBarcode(code), modifier = Modifier.testTag("portion-lookup"), onClick = {
                    if (!looking && !scanning && validBarcode(code)) {
                        val query = code
                        clearItem(query)
                        looking = true
                        scope.launch {
                            try {
                                val response = search(query)
                                if (query == code) {
                                    result = response
                                    if (response is LabelResult.Found && response.product.barcode == query) {
                                        name = response.product.name
                                        density = response.product.carbohydrate
                                    }
                                }
                            } finally { looking = false }
                        }
                    }
                }) { Text(stringResource(S.apex9_food_lookup)) }
            }
            Text(stringResource(S.apex9_food_privacy), style = small, color = sub)
            if (looking) LinearProgressIndicator(Modifier.fillMaxWidth())
            when (val r = result) {
                is LabelResult.Found -> if (r.product.brand.isNotEmpty()) Text(r.product.brand, style = small)
                LabelResult.Busy -> Text(stringResource(S.apex9_food_busy), color = error)
                LabelResult.NotFound -> Text(stringResource(S.apex9_food_missing), color = error)
                LabelResult.Incomplete -> Text(stringResource(S.apex9_food_incomplete), color = error)
                LabelResult.Unavailable -> Text(stringResource(S.apex9_food_offline), color = error)
                null -> Unit
            }
            HorizontalDivider()
            Text(stringResource(S.apex9_food_label), style = MaterialTheme.typography.titleMedium)
            field(name, stringResource(S.apex9_food_name), "name", ready, KeyboardType.Text) { name = it.take(100) }
            Text(stringResource(S.apex9_food_unit), style = small)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LabelUnit.entries.forEach { choice ->
                    FilterChip(selected = unit == choice, enabled = ready, onClick = { unit = choice },
                        modifier = Modifier.weight(1f).testTag("portion-" + choice.symbol), label = { Text(choice.shortName()) })
                }
            }
            unit?.let { u ->
                field(density, stringResource(S.apex9_food_density, u.shortName()), "density", ready) { density = it }
                Text(stringResource(S.apex9_food_dry), style = small, color = sub)
                field(size, stringResource(S.apex9_food_amount, u.shortName()), "size", ready) { size = it }
                if (size.isNotBlank() && density.isNotBlank() && active == null) Text(stringResource(S.apex9_food_size_limit), color = error)
            }
            OutlinedButton(enabled = ready && active != null && parts.size < 49, onClick = {
                if (active != null) {
                    parts = parts + active
                    clearItem("")
                }
            }, modifier = Modifier.fillMaxWidth().testTag("portion-next")) { Text(stringResource(S.apex9_food_add)) }
            if (parts.isNotEmpty()) {
                field(recipe, stringResource(S.apex9_food_recipe), "name-dish", ready, KeyboardType.Text) { recipe = it.take(100) }
                field(cooked, stringResource(S.apex9_food_yield), "yield", ready) { cooked = it }
                field(serving, stringResource(S.apex9_food_share), "share", ready) { serving = it }
                if (active != null && cooked.isNotBlank() && serving.isNotBlank() && draft == null)
                    Text(stringResource(S.apex9_food_invalid), color = error)
            }
            if (draft != null) {
                HorizontalDivider()
                Text(stringResource(S.apex9_food_total, draft.grams), style = MaterialTheme.typography.titleLarge)
                val allowed = current == null || limit != null && draft.grams in 1..limit
                if (!allowed) Text(stringResource(S.apex9_food_size_limit), color = error)
                if (current != null) Text(stringResource(S.apex9_food_edit), style = small, color = sub)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("portion-check")
                    .toggleable(checked, enabled = ready && allowed, role = Role.Checkbox) { checked = it },
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, onCheckedChange = null, enabled = ready && allowed)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(S.apex9_food_check))
                }
                Button(onClick = { if (checked && ready && allowed) onDraft(draft) }, enabled = ready && allowed && checked,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("portion-apply")) {
                    Text(if (current != null) stringResource(S.apex9_food_replace, current, draft.grams) else stringResource(S.apex9_food_draft))
                }
            }
        }
    }
}
