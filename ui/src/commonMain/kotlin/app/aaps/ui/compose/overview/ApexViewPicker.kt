package app.aaps.ui.compose.overview

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.ui.compose.LocalPreferences
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings

/** Keep the enabled flag shared with Apex7. Only the hybrid layout needs a new bit. */
@Composable
internal fun ApexViewPicker(expanded: MutableState<Boolean>, native: MutableState<Boolean>) {
    val preferences = LocalPreferences.current
    val current = if (!expanded.value) 0 else if (native.value) 1 else 2
    val colors = apexPalette()
    val labels = listOf(UiStrings.apex_view_default, UiStrings.apex_view_combined, UiStrings.apex_view_full)
    val choose: (Int) -> Unit = { index ->
        if (index != current) {
            if (index > 0) {
                preferences.put(BooleanNonKey.OverviewApexNativeHeader, index == 1)
                native.value = index == 1
            }
            if (expanded.value != (index > 0)) {
                preferences.put(BooleanNonKey.OverviewEnhanced, index > 0)
                expanded.value = index > 0
            }
        }
    }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        shape = RoundedCornerShape(14.dp),
        color = if (current == 0) MaterialTheme.colorScheme.surfaceContainer else colors.panel
    ) {
        BoxWithConstraints(Modifier.padding(3.dp).selectableGroup()) {
            val stacked = maxWidth < 306.dp * LocalDensity.current.fontScale
            val button: @Composable (Int, Modifier) -> Unit = { i, modifier ->
                val selected = current == i
                Surface(
                    modifier = modifier.testTag("apex-view-$i")
                        .selectable(selected, role = Role.Tab, onClick = { choose(i) }),
                    shape = RoundedCornerShape(11.dp),
                    color = if (selected) colors.raised else Color.Transparent
                ) {
                    Box(Modifier.heightIn(min = 44.dp).padding(horizontal = 2.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
                        Text(stringResource(labels[i]), textAlign = TextAlign.Center,
                            color = if (selected) colors.cyan else colors.muted,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                    }
                }
            }
            if (stacked) Column { labels.indices.forEach { button(it, Modifier.fillMaxWidth()) } }
            else Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                labels.indices.forEach { button(it, Modifier.weight(1f).fillMaxHeight()) }
            }
        }
    }
}
