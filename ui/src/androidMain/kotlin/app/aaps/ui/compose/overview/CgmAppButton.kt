package app.aaps.ui.compose.overview

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.icons.IcGenericCgm
import app.aaps.core.ui.compose.icons.IcSiSensor
import app.aaps.core.ui.compose.icons.IcXDrip
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings

internal data class CgmApp(val id: String, val title: String)

internal fun cgmChoices(launchable: (String) -> Boolean) = listOf(
    CgmApp("com.microtech.aidexx.lumi.mmoll", "Lumiflex"),
    CgmApp("tk.glucodata.ng", "JugglucoNG"),
    CgmApp("tk.glucodata", "Juggluco"),
    CgmApp("com.sisensing.rusibionics", "Sibionics"),
    CgmApp("com.eveningoutpost.dexdrip", "xDrip+")
).filter { launchable(it.id) }

/** Explicit launcher actions only. No package enumeration at startup and no sensor selection. */
@Composable
internal actual fun CgmAppButton() {
    val context = LocalContext.current
    var candidates by remember { mutableStateOf<List<CgmApp>?>(null) }
    var failed by remember { mutableStateOf(false) }
    fun intent(id: String) = try {
        context.packageManager.getLaunchIntentForPackage(id)?.takeIf { it.component?.packageName == id }
    } catch (_: SecurityException) { null }
    fun open(app: CgmApp) {
        candidates = null
        try {
            val launch = intent(app.id) ?: throw ActivityNotFoundException()
            context.startActivity(launch.addCategory(Intent.CATEGORY_LAUNCHER))
        } catch (_: ActivityNotFoundException) {
            failed = true
        } catch (_: SecurityException) {
            failed = true
        }
    }
    TextButton(onClick = {
        val installed = cgmChoices { intent(it) != null }
        installed.singleOrNull()?.let { open(it) } ?: run { candidates = installed }
    }, modifier = Modifier.testTag("apex9-cgm-launch").heightIn(min = 48.dp)) {
        Icon(Icons.Default.OpenInNew, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(UiStrings.apex9_open_cgm))
    }
    val apps = candidates.orEmpty()
    if (failed || candidates != null) {
        fun dismiss() { candidates = null; failed = false }
        AlertDialog(
            onDismissRequest = ::dismiss,
            title = { Text(stringResource(UiStrings.apex9_cgm_title)) },
            text = {
                if (apps.isEmpty()) Text(stringResource(if (failed) UiStrings.apex9_cgm_failed else UiStrings.apex9_cgm_missing))
                else Column {
                    apps.forEach { app ->
                        TextButton({ open(app) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            val symbol = when (app.id) {
                                "com.sisensing.rusibionics" -> IcSiSensor
                                "com.eveningoutpost.dexdrip" -> IcXDrip
                                else -> IcGenericCgm
                            }
                            Icon(symbol, null, Modifier.size(24.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(app.title, Modifier.weight(1f))
                            Icon(Icons.Default.OpenInNew, null, Modifier.size(18.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(::dismiss) { Text(stringResource(CoreUiStrings.close)) } }
        )
    }
}
