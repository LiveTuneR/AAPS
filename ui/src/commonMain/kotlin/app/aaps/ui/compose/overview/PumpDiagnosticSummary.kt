package app.aaps.ui.compose.overview

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.aaps.core.data.diagnostics.PumpDiagnosticState
import app.aaps.core.interfaces.pump.PumpDiagnostics
import app.aaps.core.interfaces.pump.snapshotOrNull
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings

/** Uses only the existing overview clock and pump events, with no new polling or hardware access. */
@Composable
internal fun PumpDiagnosticSummary(provider: PumpDiagnostics, now: Long, lastData: Long?, activity: String?) {
    val date = LocalDateUtil.current
    val (sampledAt, sample) = remember(provider, now, lastData, activity) {
        date.now() to provider.snapshotOrNull()
    }
    val state = sample ?: return
    val link = stringResource(when (state.linkState) {
        PumpDiagnosticState.Link.STOPPED -> UiStrings.driver_status_stopped
        PumpDiagnosticState.Link.DISCONNECTED -> UiStrings.driver_status_disconnected
        PumpDiagnosticState.Link.CONNECTING -> UiStrings.driver_status_connecting
        PumpDiagnosticState.Link.HANDSHAKING -> UiStrings.driver_status_handshaking
        PumpDiagnosticState.Link.READY -> UiStrings.driver_status_ready
        PumpDiagnosticState.Link.INCOMPATIBLE -> UiStrings.driver_status_incompatible
        PumpDiagnosticState.Link.BACKOFF -> UiStrings.driver_status_backoff
    })
    val colors = MaterialTheme.colorScheme
    val text = MaterialTheme.typography
    Surface(color = colors.surfaceContainerHigh, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(UiStrings.driver_status_title, date.timeStringWithSeconds(sampledAt)),
                modifier = Modifier.semantics { heading() }, style = text.titleSmall)
            Text(stringResource(UiStrings.driver_status_link, link, state.queuedCommands), style = text.bodyMedium)
            if (state.bolusReconciliationRequired) {
                Text(stringResource(UiStrings.driver_status_reconciliation), style = text.bodyMedium, color = colors.error)
            }
            state.pendingAgeMs?.let {
                Text(stringResource(UiStrings.driver_status_wait, it / 1000), style = text.bodyMedium)
            }
            state.firmware?.let { firmware ->
                state.protocol?.let { protocol ->
                    Text(stringResource(UiStrings.driver_status_software, firmware.toString(), protocol.toString()),
                        style = text.bodyMedium, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}
