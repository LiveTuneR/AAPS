package app.aaps.ui.compose.overview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.data.diagnostics.PumpDiagnosticState
import app.aaps.core.data.diagnostics.PumpDiagnosticState.Link
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.MealInputTiming
import app.aaps.core.interfaces.aps.mealInputTiming
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.overview.SmbState
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.pump.PumpDiagnostics
import app.aaps.core.interfaces.pump.snapshotOrNull
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalDecimalFormatter
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings
import app.aaps.ui.compose.main.MainViewModel
import app.aaps.ui.compose.overview.chips.ChipsViewModel
import app.aaps.ui.compose.overview.graphs.GraphViewModel
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.StateFlow

/** Read-only display data. Null means unavailable, including for a stale or rejected APS result. */
data class ApexOverviewInfo(
    val cr: String? = null,
    val smbRequested: String? = null,
    val smbRequestedValue: String? = null,
    val smbRequestedUnit: String? = null,
    val isfBase: String? = null,
    val isfCurrent: String? = null,
    val pumpLink: Link? = null,
    val loopAgo: String? = null,
    val loopDelayed: Boolean = false,
    val syncAgo: String? = null,
    val profilePercent: String? = null,
    val smbStatus: String? = null,
    val decisionAt: Long? = null,
    val sampledAt: Long? = null,
    val diagnostics: PumpDiagnosticState? = null,
    val forecast: ForecastReview? = null,
    val mealTiming: MealInputTiming? = null
)

internal inline fun <T> pumpDisplayValue(read: () -> T): T? = try {
    read()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

/** A time of last exchange is not evidence that the radio is currently connected.
 * Medtrum returns true from isConnected() when there is no active patch. */
internal fun currentPumpLink(pump: Pump?, initialized: Boolean?, cached: Link?): Link? {
    if (pump == null) return null
    if (initialized != true) return cached?.takeIf { it == Link.INCOMPATIBLE || it == Link.STOPPED }
    if (cached != null) return cached
    return pumpDisplayValue {
        when {
            pump.isConnected() -> Link.READY
            pump.isConnecting() -> Link.CONNECTING
            else -> Link.DISCONNECTED
        }
    }
}

internal data class OverviewDecision(
    val runAt: Long? = null,
    val at: Long? = null,
    val cr: Double? = null,
    val baseMgdl: Double? = null,
    val currentMgdl: Double? = null,
    val requested: Double? = null,
    val constrained: Double? = null,
    val forecast: ForecastReview? = null,
    val mealTiming: MealInputTiming? = null
)

private fun Double?.positive() = this?.takeIf { it.isFinite() && it > 0.0 }
private fun Double?.nonNegative() = this?.takeIf { it.isFinite() && it >= 0.0 }

/** Keep the original eleven-minute display window. Never infer a dose from a pump result. */
internal fun overviewDecision(run: Loop.LastRun?, now: Long): OverviewDecision {
    val result = run?.request ?: return OverviewDecision()
    val runAt = run.lastAPSRun.takeIf { it in 1..now }
    val at = result.date
    if (runAt == null || at !in 1..now || now - at > 660_000L || result.stoppedEarly) return OverviewDecision(runAt)
    val raw = result.rawData() as? RT ?: return OverviewDecision(runAt)
    val validSmb = result.algorithm == APSResult.Algorithm.SMB || result.algorithm == APSResult.Algorithm.AUTO_ISF
    val input = result.oapsProfile
    val auto = result.oapsProfileAutoIsf
    // A dynamic input sensitivity is not necessarily the profile sensitivity. In that case the
    // existing sensitivity chip supplies the base, when available. No insulin formula is run here.
    val base = input?.sens.positive()?.takeIf { result.algorithm == APSResult.Algorithm.SMB && !raw.runningDynamicIsf }
    val current = result.variableSens.positive() ?: base?.takeIf { raw.sensitivityRatio == 1.0 }
    val requested = result.smb.nonNegative()?.takeIf { validSmb }
    val constrained = run.constraintsProcessed?.takeIf { it.date == at && it.algorithm == result.algorithm }?.smb.nonNegative()
    return OverviewDecision(runAt, at, (input?.carb_ratio ?: auto?.carb_ratio).positive(), base, current, requested, constrained,
        forecastReview(result, raw, at, now, requested, constrained), result.mealInputTiming())
}

/** A zero request says nothing about eligibility. A positive processed request is not delivery. */
internal fun overviewSmbStatus(decision: OverviewDecision, enabled: Boolean, reconciliation: Boolean): String? = when {
    reconciliation -> "BLOCKED"
    !enabled -> "OFF"
    decision.requested == null || decision.requested <= 0.0 || decision.constrained == null -> null
    decision.constrained == 0.0 -> "BLOCKED"
    else -> "ON"
}

/** Use the same switch and last-loop state as the stock header and Wear. A pump reconciliation
 * or a constrained request still takes precedence over a positive status. */
internal fun overviewSmbStatus(decision: OverviewDecision, state: SmbState, reconciliation: Boolean): String =
    when {
        reconciliation -> "BLOCKED"
        state != SmbState.ON -> state.name
        else -> overviewSmbStatus(decision, enabled = true, reconciliation = false) ?: state.name
    }

internal fun delayedLoop(now: Long, since: Long?, lastRun: Long?): Boolean {
    if (since == null || since !in 1..now || (lastRun != null && lastRun > now)) return false
    return now - maxOf(since, lastRun ?: since) > 660_000L
}

@Composable
private fun ageLabel(now: Long, at: Long?): String? {
    if (at == null || at !in 1..now) return null
    val seconds = (now - at) / 1000
    return when {
        seconds < 60 -> stringResource(UiStrings.apex_snapshot_seconds, seconds)
        seconds < 3600 -> stringResource(UiStrings.apex_snapshot_minutes, seconds / 60)
        seconds < 86400 -> stringResource(UiStrings.apex_snapshot_hours, seconds / 3600)
        else -> stringResource(UiStrings.apex_snapshot_days, seconds / 86400)
    }
}

@Composable
internal fun apexOverviewInfo(
    vm: MainViewModel,
    graph: GraphViewModel,
    chips: ChipsViewModel,
    pump: Pump?,
    initialized: Boolean?,
    pumpDataTime: StateFlow<Long>?,
    pumpActivity: String?,
    smbState: SmbState
): ApexOverviewInfo {
    val profile by vm.overviewProfile.collectAsStateWithLifecycle()
    val mode by vm.overviewMode.collectAsStateWithLifecycle()
    val tick by graph.nowTimestamp.collectAsStateWithLifecycle()
    val predictions by graph.predictionsFlow.collectAsStateWithLifecycle()
    val sensitivity by chips.sensitivityUiState.collectAsStateWithLifecycle()
    val lastData = pumpDataTime?.collectAsStateWithLifecycle()?.value
    val date = LocalDateUtil.current
    val now = remember(tick, predictions, sensitivity, profile, lastData, pumpActivity) { date.now() }
    val latest = remember(vm, now, pump) { vm.overviewDecision(now) }
    val activeProfile = profile?.takeIf { it.isLoaded && it.timestamp <= now &&
        (it.duration <= 0 || it.timestamp <= 0 || now - it.timestamp < it.duration) }
    // Never combine a newer profile switch with an older calculation.
    val decision = latest.takeIf { it.at != null && activeProfile != null && it.at >= activeProfile.timestamp }
    val decimal = LocalDecimalFormatter.current
    val units = LocalProfileUtil.current
    fun isf(mgdl: Double?) = mgdl?.let { decimal.to2Decimal(units.fromMgdlToUnits(it)) }
    val amount = decision?.requested?.let { decimal.to2Decimal(it) }
    val unit = if (amount != null) stringResource(CoreUiStrings.insulin_unit_shortname) else null
    val diagnostics = remember(pump, initialized, now) {
        (pump as? PumpDiagnostics)?.snapshotOrNull()
    }
    val link = remember(pump, initialized, now, diagnostics) {
        currentPumpLink(pump, initialized, diagnostics?.linkState)
    }
    return ApexOverviewInfo(
        cr = decision?.cr?.let { decimal.to2Decimal(it) },
        smbRequested = if (amount != null && unit != null) "$amount $unit" else null,
        smbRequestedValue = amount,
        smbRequestedUnit = unit,
        isfBase = isf(decision?.baseMgdl) ?: sensitivity.isfFrom.takeIf { decision != null && it.isNotBlank() },
        isfCurrent = isf(decision?.currentMgdl) ?: sensitivity.isfTo.takeIf { decision != null && it.isNotBlank() },
        pumpLink = link,
        loopAgo = ageLabel(now, latest.runAt),
        loopDelayed = vm.config.APS && delayedLoop(now, mode?.takeIf { it.mode.isLoopRunning() }?.timestamp, latest.runAt),
        syncAgo = ageLabel(now, lastData),
        profilePercent = activeProfile?.percentage?.takeIf { it > 0 }?.let { "$it%" },
        smbStatus = if (vm.config.APS) overviewSmbStatus(decision ?: OverviewDecision(), smbState,
            diagnostics?.bolusReconciliationRequired == true) else null,
        decisionAt = decision?.at,
        mealTiming = decision?.mealTiming,
        sampledAt = now,
        diagnostics = diagnostics,
        forecast = decision?.forecast
    )
}
