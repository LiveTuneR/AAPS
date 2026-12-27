package app.aaps.ui.compose.overview

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** Dashboard surfaces. Glucose and clinical alarms retain AAPS status colours. */
@Immutable
internal data class ApexPalette(
    val dark: Boolean,
    val backdrop: Color, val panel: Color, val raised: Color,
    val text: Color, val muted: Color, val outline: Color,
    val cyan: Color, val green: Color, val amber: Color, val violet: Color
)

private val midnight = ApexPalette(
    true, Color(0xFF0C111B), Color(0xFF161E2D), Color(0xFF202C40),
    Color(0xFFF7FAFF), Color(0xFFB6C5DA), Color(0xFF36465F),
    Color(0xFF74DEEF), Color(0xFF5DE49B), Color(0xFFFFC276), Color(0xFFC2ADFF)
)
private val daylight = ApexPalette(
    false, Color(0xFFF1F5FA), Color(0xFFFFFFFF), Color(0xFFE5EDF8),
    Color(0xFF142238), Color(0xFF455771), Color(0xFFBECBDC),
    Color(0xFF006778), Color(0xFF03683D), Color(0xFF8A4C00), Color(0xFF6643A7)
)

@Composable
internal fun apexPalette() = if (MaterialTheme.colorScheme.surface.luminance() < 0.4f) midnight else daylight
