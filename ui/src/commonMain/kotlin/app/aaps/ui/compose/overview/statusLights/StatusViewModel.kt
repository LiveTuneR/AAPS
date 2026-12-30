package app.aaps.ui.compose.overview.statusLights

import app.aaps.ui.compose.careDialog.sensorPlanEnd

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.TE
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.nsclient.ProcessedDeviceStatusData
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventConfigBuilderChange
import app.aaps.core.interfaces.rx.events.EventInitializationChanged
import app.aaps.core.interfaces.rx.events.EventNsClientStatusUpdated
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.IntPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.CoreUiStrings
import app.aaps.ui.UiStrings
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.icons.IcCannulaChange
import app.aaps.core.ui.compose.icons.IcCgmInsert
import app.aaps.core.ui.compose.icons.IcPatchPump
import app.aaps.core.ui.compose.icons.IcPumpBattery
import app.aaps.core.ui.compose.icons.IcPumpCartridge
import app.aaps.core.ui.compose.pump.tickerFlow
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext

// Registers itself: @ViewModelKey infers the key from the class. No graph entry, and deliberately
// unscoped so each screen gets its own.
@OptIn(ExperimentalCoroutinesApi::class)
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class StatusViewModel(
    private val rh: TextResolver,
    private val activePlugin: ActivePlugin,
    private val profileFunction: ProfileFunction,
    private val config: Config,
    private val persistenceLayer: PersistenceLayer,
    private val dateUtil: DateUtil,
    private val rxBus: RxBus,
    private val preferences: Preferences,
    private val tddCalculator: TddCalculator,
    private val decimalFormatter: DecimalFormatter,
    private val processedDeviceStatusData: ProcessedDeviceStatusData
) : ViewModel() {

    private val refresh = StatusRefresh(viewModelScope, ::readStatus, ::readCannulaUsage)
    val uiState: StateFlow<StatusUiState> = refresh.uiState

    init {
        refresh.subscribers
            .map { it > 0 }
            .distinctUntilChanged()
            .flatMapLatest { visible ->
                if (visible) refreshTriggers().onEach { reset ->
                    if (reset) refresh.reset() else refresh.request()
                } else {
                    refresh.stop()
                    emptyFlow()
                }
            }
            .launchIn(viewModelScope)
    }

    // True invalidates the displayed pump or database identity before any new reads.
    private fun refreshTriggers(): Flow<Boolean> = merge(
        tickerFlow(60_000L).map { false },
        rxBus.toFlow(EventInitializationChanged::class).map { true },
        rxBus.toFlow(EventConfigBuilderChange::class).map { true },
        persistenceLayer.observeChanges(TE::class).map { false },
        persistenceLayer.databaseClearedFlow.map { true },
        rxBus.toFlow(EventNsClientStatusUpdated::class).map { false },
        pumpLevelChanges().map { false }
    )

    /**
     * Reservoir and battery level are the only values here that come from the pump. Both are StateFlows,
     * so they emit only when the value really changes. Pump status events were used before, and they came
     * many times per connection with nothing changed (#5246). Selecting another pump gives other flows,
     * so the collection starts again on [EventConfigBuilderChange].
     */
    private fun pumpLevelChanges(): Flow<Unit> =
        rxBus.toFlow(EventConfigBuilderChange::class)
            .map { }
            .onStart { emit(Unit) }
            .flatMapLatest {
                val pump = activePlugin.activePump
                // drop(1): a StateFlow sends its current value first, which is not a change
                merge(pump.reservoirLevel.drop(1), pump.batteryLevel.drop(1)).map { }
            }

    private suspend fun readStatus(): StatusSnapshot {
        val pump = activePlugin.activePump
        val description = pump.pumpDescription
        val patch = description.isPatchPump
        val sensorStatus = buildSensorStatus()
        val insulinStatus = buildInsulinStatus(patch, description.maxReservoirReading.toDouble())
        val change = withContext(aapsIoDispatcher) {
            persistenceLayer.getLastTherapyRecordUpToNow(TE.Type.CANNULA_CHANGE)
        }
        val snapshot = StatusUiState(
            sensorStatus = sensorStatus,
            insulinStatus = insulinStatus,
            cannulaStatus = buildCannulaStatus(change, patch),
            batteryStatus = if (!patch || description.useHardwareLink) buildBatteryStatus() else null,
            showFill = description.isRefillingCapable && pump.isInitialized(),
            showPumpBatteryChange = description.isBatteryReplaceable || pump.isBatteryChangeLoggingEnabled(),
            isPatchPump = patch
        )
        return StatusSnapshot(snapshot, change?.let { CannulaPeriod(it.id, it.version, it.timestamp, pump.model(), patch) })
    }

    private suspend fun buildSensorStatus(): StatusItem {
        val event = withContext(aapsIoDispatcher) {
            persistenceLayer.getLastTherapyRecordUpToNow(TE.Type.SENSOR_CHANGE)
        }
        val bgSource = activePlugin.activeBgSource
        // Sensor battery: not shown in Overview (compact), shown in Actions (expanded) unless AAPSCLIENT
        val hasBattery = !config.AAPSCLIENT && bgSource.sensorBatteryLevel != -1
        val level = if (hasBattery) rh.gs(CoreUiStrings.units_format_percent, bgSource.sensorBatteryLevel) else null
        val levelPercent = if (hasBattery) bgSource.sensorBatteryLevel / 100f else -1f

        return StatusItem(
            label = rh.gs(CoreUiStrings.sensor_label),
            age = event?.let { formatAge(it.timestamp) } ?: "-",
            changedAt = event?.timestamp,
            plannedSensorEnd = event?.sensorPlanEnd(),
            ageStatus = event?.let { getAgeStatus(it.timestamp, IntKey.OverviewSageWarning, IntKey.OverviewSageCritical) } ?: StatusLevel.UNSPECIFIED,
            agePercent = event?.let { getAgePercent(it.timestamp, IntKey.OverviewSageCritical) } ?: 0f,
            level = level,
            levelStatus = if (levelPercent >= 0) getLevelStatus((levelPercent * 100).toDouble(), IntKey.OverviewSbatWarning, IntKey.OverviewSbatCritical) else StatusLevel.UNSPECIFIED,
            levelPercent = if (levelPercent >= 0) 1f - levelPercent else -1f,
            icon = IcCgmInsert,
            compactLevel = false // Overview: sensor battery not shown
        )
    }

    private suspend fun buildInsulinStatus(isPatchPump: Boolean, maxReading: Double): StatusItem {
        val event = withContext(aapsIoDispatcher) {
            persistenceLayer.getLastTherapyRecordUpToNow(TE.Type.INSULIN_CHANGE)
        }
        // AAPSCLIENT: local activePump is VirtualPump with a stale hardcoded reservoir.
        // The followed pump's real reservoir arrives via NS device status (already in display units).
        val reservoirLevel = if (config.AAPSCLIENT) {
            processedDeviceStatusData.pumpData?.reservoir ?: 0.0
        } else {
            // Concentration comes from the running profile, which owns the authoritative iCfg. With no
            // profile there is no IU conversion to make, so the reservoir reads as unavailable — 0.0
            // takes the existing "-" / UNSPECIFIED branch below rather than showing a mis-scaled figure.
            // The same when the pump has not told it yet.
            profileFunction.getProfile()?.let { activePlugin.activePump.reservoirLevel.value?.iU(it.insulinConcentration()) } ?: 0.0
        }
        // A patch pump measures its reservoir only up to maxReading, so above it the value is shown as "50+".
        // AAPSClient cannot know the master's pump: there the master sends its limit as the reservoir, with a
        // display override that marks it (PumpStatusProviderImpl).
        val aboveMeasuringRange: Double? = when {
            config.AAPSCLIENT                           -> reservoirLevel.takeIf { processedDeviceStatusData.pumpData?.reservoirDisplayOverride?.isNotEmpty() == true }
            isPatchPump && reservoirLevel >= maxReading -> maxReading
            else                                        -> null
        }
        val level: String? = if (reservoirLevel > 0) {
            if (aboveMeasuringRange != null) {
                rh.gs(CoreUiStrings.value_with_unit, decimalFormatter.to0Decimal(aboveMeasuringRange) + "+", rh.gs(CoreUiStrings.insulin_unit_shortname))
            } else {
                rh.gs(CoreUiStrings.value_with_unit, decimalFormatter.to0Decimal(reservoirLevel), rh.gs(CoreUiStrings.insulin_unit_shortname))
            }
        } else null

        return StatusItem(
            label = rh.gs(CoreUiStrings.insulin_label),
            age = event?.let { formatAge(it.timestamp) } ?: "-",
            changedAt = event?.timestamp,
            ageStatus = event?.let { getAgeStatus(it.timestamp, IntKey.OverviewIageWarning, IntKey.OverviewIageCritical) } ?: StatusLevel.UNSPECIFIED,
            agePercent = event?.let { getAgePercent(it.timestamp, IntKey.OverviewIageCritical) } ?: 0f,
            level = level,
            levelStatus = if (reservoirLevel > 0) getLevelStatus(reservoirLevel, IntKey.OverviewResWarning, IntKey.OverviewResCritical) else StatusLevel.UNSPECIFIED,
            levelPercent = -1f, // No progress bar - reservoir sizes vary by pump
            icon = IcPumpCartridge,
            compactAge = !isPatchPump, // Overview: insulin age hidden for patch pumps
        )
    }

    private suspend fun readCannulaUsage(since: Long): String? {
        val usage = withContext(aapsIoDispatcher) {
            tddCalculator.calculateIntervalWithCachedDays(since, dateUtil.now(), allowMissingData = false)?.totalAmount ?: 0.0
        }
        return if (usage > 0) rh.gs(CoreUiStrings.value_with_unit, decimalFormatter.to0Decimal(usage), rh.gs(CoreUiStrings.insulin_unit_shortname)) else null
    }

    private fun buildCannulaStatus(event: TE?, isPatchPump: Boolean): StatusItem {
        val label = if (isPatchPump) rh.gs(CoreUiStrings.patch_pump) else rh.gs(CoreUiStrings.cannula)
        val icon = if (isPatchPump) IcPatchPump else IcCannulaChange

        return StatusItem(
            label = label,
            age = event?.let { formatAge(it.timestamp) } ?: "-",
            changedAt = event?.timestamp,
            ageStatus = event?.let { getAgeStatus(it.timestamp, IntKey.OverviewCageWarning, IntKey.OverviewCageCritical) } ?: StatusLevel.UNSPECIFIED,
            agePercent = event?.let { getAgePercent(it.timestamp, IntKey.OverviewCageCritical) } ?: 0f,
            level = null,
            levelStatus = StatusLevel.UNSPECIFIED, // Usage doesn't have warning thresholds
            levelPercent = -1f,
            icon = icon,
            compactLevel = false // Overview: cannula usage not shown
        )
    }

    private suspend fun buildBatteryStatus(): StatusItem? {
        val pump = activePlugin.activePump
        val hasAge = pump.pumpDescription.isBatteryReplaceable || pump.isBatteryChangeLoggingEnabled()

        // Eros doesn't report battery itself, but RileyLink alternatives may
        val erosBatteryLinkAvailable = pump.model() == PumpType.OMNIPOD_EROS && pump.isUseRileyLinkBatteryLevel()
        val batteryLevelValue = pump.batteryLevel.value?.toDouble()
        val hasLevel = batteryLevelValue != null && (pump.model().supportBatteryLevel || erosBatteryLinkAvailable)

        // If neither age nor level can be shown, skip entirely
        if (!hasAge && !hasLevel) return null

        val event = if (hasAge) withContext(aapsIoDispatcher) {
            persistenceLayer.getLastTherapyRecordUpToNow(TE.Type.PUMP_BATTERY_CHANGE)
        } else null

        // AAPSCLIENT: followed pump's battery is shown in the NSClient status card,
        // so suppress it here (no "n/a" placeholder cluttering the pill).
        val showLevel = !config.AAPSCLIENT && hasLevel

        // Overview compact: pbLevel.visibility based on pump model only (Eros OR not Combo/Dash)
        val useBatteryLevel = pump.model() == PumpType.OMNIPOD_EROS
            || (pump.model() != PumpType.ACCU_CHEK_COMBO && pump.model() != PumpType.OMNIPOD_DASH)

        return StatusItem(
            label = rh.gs(CoreUiStrings.pb_label),
            age = event?.let { formatAge(it.timestamp) } ?: "-",
            changedAt = event?.timestamp,
            ageStatus = event?.let { getAgeStatus(it.timestamp, IntKey.OverviewBageWarning, IntKey.OverviewBageCritical) } ?: StatusLevel.UNSPECIFIED,
            agePercent = event?.let { getAgePercent(it.timestamp, IntKey.OverviewBageCritical) } ?: 0f,
            level = if (showLevel) rh.gs(CoreUiStrings.units_format_percent, batteryLevelValue.toInt()) else null,
            levelStatus = if (showLevel) getLevelStatus(batteryLevelValue, IntKey.OverviewBattWarning, IntKey.OverviewBattCritical) else StatusLevel.UNSPECIFIED,
            levelPercent = if (showLevel) 1f - (batteryLevelValue.toFloat() / 100f) else -1f,
            icon = IcPumpBattery,
            compactAge = hasAge, // Overview: pbAge shown only if replaceable/logging
            compactLevel = showLevel && useBatteryLevel, // hidden when no level value (e.g., AAPSCLIENT)
            expandedLevel = showLevel
        )
    }

    // Always the short form, on every screen size: a status row is read at a glance, and the long
    // words ("3 days 4 hours") pushed the row's own name out of its place on a narrow screen.
    // The days part is left out while there is none, so a fresh sensor reads "4h" and not "0d4h".
    private fun formatAge(timestamp: Long): String {
        val diff = dateUtil.computeDiff(timestamp, dateUtil.now())
        return if (diff.days == 0L) rh.gs(UiStrings.status_age_short_hours, diff.hours)
        else rh.gs(UiStrings.status_age_short, diff.days, diff.hours)
    }

    private fun getAgeStatus(timestamp: Long, warnKey: IntPreferenceKey, urgentKey: IntPreferenceKey): StatusLevel {
        val warnHours = preferences.get(warnKey)
        val urgentHours = preferences.get(urgentKey)
        val ageHours = (dateUtil.now() - timestamp) / (1000 * 60 * 60)
        return when {
            ageHours >= urgentHours -> StatusLevel.CRITICAL
            ageHours >= warnHours   -> StatusLevel.WARNING
            else                    -> StatusLevel.NORMAL
        }
    }

    private fun getAgePercent(timestamp: Long, urgentKey: IntPreferenceKey): Float {
        val urgentHours = preferences.get(urgentKey)
        if (urgentHours <= 0) return 0f
        val ageHours = (dateUtil.now() - timestamp) / (1000.0 * 60 * 60)
        return (ageHours / urgentHours).coerceIn(0.0, 1.0).toFloat()
    }

    private fun getLevelStatus(level: Double, warnKey: IntKey, criticalKey: IntKey): StatusLevel {
        val warn = preferences.get(warnKey)
        val critical = preferences.get(criticalKey)
        return when {
            level <= critical -> StatusLevel.CRITICAL
            level <= warn     -> StatusLevel.WARNING
            else              -> StatusLevel.NORMAL
        }
    }
}
