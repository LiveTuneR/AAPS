package app.aaps.pump.apex

import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.apex.connectivity.commands.pump.Alarm
import app.aaps.pump.apex.connectivity.commands.pump.BolusEntry
import app.aaps.pump.apex.connectivity.commands.pump.StatusV1
import app.aaps.pump.apex.connectivity.commands.pump.StatusV2
import app.aaps.pump.apex.connectivity.commands.pump.Version
import app.aaps.pump.apex.misc.BatteryType
import app.aaps.pump.apex.utils.keys.ApexBooleanKey
import app.aaps.pump.apex.utils.keys.ApexDoubleKey
import app.aaps.pump.apex.utils.keys.ApexStringKey
import org.joda.time.DateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CompletableDeferred
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.AppScope
import kotlin.math.roundToInt

/**
 * @author Roman Rikhter (teledurak@gmail.com)
 */
@SingleIn(AppScope::class)
class ApexPump @Inject constructor(
    val preferences: Preferences,
) {
    private val _lastDataTime = MutableStateFlow(0L)
    internal val refillStatus = MutableStateFlow(app.aaps.pump.apex.refill.RefillStatus())
    internal val shadowStatus = MutableStateFlow(app.aaps.pump.apex.shadow.ShadowStatus())
    val lastDataTimeFlow: StateFlow<Long> = _lastDataTime.asStateFlow()

    private val _lastBolusTime = MutableStateFlow<Long?>(null)
    val lastBolusTimeFlow: StateFlow<Long?> = _lastBolusTime.asStateFlow()

    private val _lastBolusAmount = MutableStateFlow<PumpInsulin?>(null)
    val lastBolusAmountFlow: StateFlow<PumpInsulin?> = _lastBolusAmount.asStateFlow()

    private val _reservoir = MutableStateFlow(PumpInsulin(0.0))
    val reservoirFlow: StateFlow<PumpInsulin> = _reservoir.asStateFlow()

    private val _battery = MutableStateFlow<Int?>(null)
    val batteryFlow: StateFlow<Int?> = _battery.asStateFlow()

    private val _basalProfiles = MutableStateFlow<Map<Int, List<Double>>>(emptyMap())
    val basalProfilesFlow: StateFlow<Map<Int, List<Double>>> = _basalProfiles.asStateFlow()

    val basalProfiles: Map<Int, List<Double>>
        get() = _basalProfiles.value

    private var _status: PumpStatus? = null
    val status: PumpStatus?
        get() = _status

    val batteryLevel: BatteryLevel
        get() = status?.batteryLevel ?: BatteryLevel(0, 0.0, true)

    val isAdvancedBolusEnabled: Boolean
        get() = status?.isAdvancedBolusEnabled ?: false

    val currentBasalPattern: Int
        get() = status?.currentBasalPattern ?: 0

    val maxBasal: Double
        get() = status?.maxBasal ?: 0.0

    val maxBolus: Double
        get() = status?.maxBolus ?: 0.0

    val dateTime: DateTime
        get() = status?.dateTime ?: DateTime(0)

    val reservoirLevel: Double
        get() = status?.reservoirLevel ?: 0.0

    val alarms: List<Alarm>
        get() = status?.alarms ?: listOf()

    val tbr: TBR?
        get() = status?.tbr

    val basal: Basal?
        get() = status?.basal

    val isSuspended: Boolean
        get() = basal == null

    val isTBRunning: Boolean
        get() = tbr != null

    val isBolusing: Boolean
        get() = inProgressBolus != null

    val settingsAreUnadvised: Boolean
        get() = isAdvancedBolusEnabled || currentBasalPattern != ApexService.USED_BASAL_PATTERN_INDEX

    var lastV1: StatusV1? = null
    var lastV2: StatusV2? = null

    var inProgressBolus: InProgressBolus? = null
    var lastBolus: BolusEntry? = null
        set(value) {
            field = value
            _lastBolusTime.value = value?.dateTime?.millis
            _lastBolusAmount.value = value?.let { PumpInsulin(it.standardPerformed * 0.025) }
        }
    var firmwareVersion: Version? = null
    var serialNumber: String = ""
    var isInitialized: Boolean = false

    fun updateFromV1(obj: StatusV1): StatusUpdate {
        val updates = arrayListOf<Update>()
        val new = PumpStatus(
            batteryLevel = BatteryLevel(obj.batteryLevel!!.approximatePercentage, batteryLevel.voltage, true),
            isAdvancedBolusEnabled = obj.advancedBolusEnabled,
            currentBasalPattern = obj.currentBasalPattern,
            maxBasal = obj.maxBasal * 0.025,
            maxBolus = obj.maxBolus * 0.025,
            tbr = if (obj.isTemporaryBasalActive) TBR(
                if (obj.temporaryBasalRateIsAbsolute) obj.temporaryBasalRate * 0.025 else null,
                if (obj.temporaryBasalRateIsAbsolute) null else obj.temporaryBasalRate,
                obj.temporaryBasalRateIsAbsolute,
                obj.temporaryBasalRateDuration,
                obj.temporaryBasalRateElapsed,
            ) else null,
            basal = if (obj.currentBasalRate == UShort.MAX_VALUE.toInt())
                null
            else Basal(
                obj.currentBasalRate * 0.025,
                obj.currentBasalEndHour,
                obj.currentBasalEndMinute,
            ),
            dateTime = obj.dateTime,
            reservoirLevel = obj.reservoir / 1000.0,
            alarms = obj.alarms
        )

        // All changes belong to one status frame. Do not lose an alarm behind a basal change.
        if (new.basal != basal) updates.add(Update.BasalChanged)
        if (new.tbr != tbr) updates.add(Update.TBRChanged)
        if (new.maxBasal != maxBasal || new.maxBolus != maxBolus) updates.add(Update.ConstraintsChanged)
        if (new.currentBasalPattern != currentBasalPattern || new.isAdvancedBolusEnabled != isAdvancedBolusEnabled)
            updates.add(Update.UnadvisedSettingsChanged)
        if (new.batteryLevel != batteryLevel) updates.add(Update.BatteryChanged)
        if (new.reservoirLevel != reservoirLevel) updates.add(Update.ReservoirChanged)
        if (new.alarms != alarms) updates.add(Update.AlarmsChanged)

        lastV1 = obj

        val ret = StatusUpdate(
            changes = updates,
            previous = status,
            current = new,
        )
        _status = new
        publishStatus(new)
        return ret
    }

    private fun calcFromVoltage(voltage: Double): Int {
        val batteryType = BatteryType.valueOf(preferences.get(ApexStringKey.CalcBatteryType))
        val lowVoltage = when (batteryType) {
            BatteryType.Custom -> preferences.get(ApexDoubleKey.BatteryLowVoltage)
            else -> batteryType.lowVoltage
        }
        val highVoltage = when (batteryType) {
            BatteryType.Custom -> preferences.get(ApexDoubleKey.BatteryHighVoltage)
            else -> batteryType.highVoltage
        }

        // Credits: Medtronic pump driver
        val percent = (voltage - lowVoltage) / (highVoltage - lowVoltage)
        var percentInt = (percent * 100.0).toInt()
        if (percentInt < 0) percentInt = 1
        if (percentInt > 100) percentInt = 100

        if (batteryLevel.percentage == 0) return 0
        return percentInt
    }

    fun updateFromV2(obj: StatusV2): StatusUpdate {
        val percentage = if (preferences.get(ApexBooleanKey.CalculateBatteryPercentage))
            calcFromVoltage(obj.batteryVoltage)
        else
            batteryLevel.percentage

        val new = PumpStatus(
            batteryLevel = BatteryLevel(percentage, obj.batteryVoltage, false),
            dateTime = dateTime,
            reservoirLevel = reservoirLevel,
            tbr = tbr,
            alarms = alarms,
            currentBasalPattern = currentBasalPattern,
            maxBasal = maxBasal,
            maxBolus = maxBolus,
            basal = basal,
            isAdvancedBolusEnabled = isAdvancedBolusEnabled,
        )
        val updates = mutableListOf<Update>()
        updates.apply { when {
            batteryLevel.voltage != new.batteryLevel.voltage -> add(Update.BatteryChanged)
        } }

        lastV2 = obj

        val ret = StatusUpdate(
            changes = updates,
            previous = status,
            current = new,
        )
        _status = new
        publishStatus(new)
        return ret
    }

    fun markDataReceived(timestamp: Long = System.currentTimeMillis()) {
        _lastDataTime.value = timestamp
    }

    fun updateBasalProfiles(profiles: Map<Int, List<Double>>) {
        _basalProfiles.value = profiles.mapValues { (_, rates) -> rates.toList() }
    }

    fun updateBasalProfile(index: Int, rates: List<Double>) {
        _basalProfiles.value = _basalProfiles.value + (index to rates.toList())
    }

    private fun publishStatus(status: PumpStatus) {
        _lastDataTime.value = System.currentTimeMillis()
        _reservoir.value = PumpInsulin(status.reservoirLevel)
        _battery.value = status.batteryLevel.percentage
    }

    data class BatteryLevel(
        val percentage: Int,
        val voltage: Double?, // v2+
        val approximate: Boolean
    )

    data class Basal(
        val rate: Double,
        val endHour: Int,
        val endMinute: Int,
    )

    data class TBR(
        val rate: Double?,
        val percentage: Int?,
        val isAbsolute: Boolean,
        val durationMinutes: Int,
        val elapsedMinutes: Int,
    ) {
        val remainingMinutes: Int get() = (durationMinutes - elapsedMinutes).coerceIn(0, durationMinutes.coerceAtLeast(0))
        fun startedAt(sampleTime: Long) = sampleTime - elapsedMinutes.coerceAtLeast(0) * 60_000L
        fun endsAt(sampleTime: Long) = startedAt(sampleTime) + durationMinutes.coerceAtLeast(0) * 60_000L
    }

    data class InProgressBolus(
        val operationUuid: String,
        var requestedDose: Double = 0.0,
        var requestedSteps: Int = 0,
        var currentDose: Double = 0.0,
        var temporaryId: Long = 0,
        var cancelled: Boolean = false,
        var detailedBolusInfo: DetailedBolusInfo,
        var failed: Boolean = false,
        var uncertain: Boolean = false,
        var lockHistory: Boolean = true,
        var useFallbackDose: Boolean = false,
        val completion: CompletableDeferred<Unit> = CompletableDeferred(),
    )

    enum class Update {
        AlarmsChanged,
        BasalChanged,
        TBRChanged,
        ConstraintsChanged,
        UnadvisedSettingsChanged,
        BatteryChanged,
        ReservoirChanged,
    }

    data class PumpStatus(
        val dateTime: DateTime,
        val batteryLevel: BatteryLevel,
        val reservoirLevel: Double,
        val alarms: List<Alarm>,
        val isAdvancedBolusEnabled: Boolean,
        val currentBasalPattern: Int,
        val maxBasal: Double,
        val maxBolus: Double,
        val tbr: TBR?,
        val basal: Basal?,
    ) {
        override fun toString() =
                "Date ${dateTime}, battery ${batteryLevel.percentage}, " +
                "reservoir ${reservoirLevel}, alarms ${alarms.joinToString(", ", "[", "]") { it.name }}, " +
                "maxBasal $maxBasal, maxBolus $maxBolus, " +
                "TBR ${tbr?.rate}, basal ${basal?.rate}"

        fun getPumpStatusIcon(): String = when {
            alarms.isNotEmpty() -> "{fa-bell}"
            basal == null -> "{fa-ban}"
            else -> "{fa-check}"
        }

        fun getPumpStatus(rh: ResourceHelper): String = when {
            alarms.isNotEmpty() -> rh.gs(R.string.overview_pump_status_alarm)
            basal == null -> rh.gs(R.string.overview_pump_status_suspended)
            else -> rh.gs(R.string.overview_pump_status_normal)
        }

        fun getBatteryIcon(): String = when {
            batteryLevel.percentage > 90 -> "{fa-battery-4}"
            batteryLevel.percentage >= 75 -> "{fa-battery-3}"
            batteryLevel.percentage >= 50 -> "{fa-battery-2}"
            batteryLevel.percentage >= 25 -> "{fa-battery-1}"
            else -> "{fa-battery-0}"
        }

        fun getBatteryLevel(rh: ResourceHelper): String = if (batteryLevel.approximate)
            rh.gs(R.string.overview_pump_battery_approximate, batteryLevel.percentage)
        else
            rh.gs(R.string.overview_pump_battery_exact, batteryLevel.percentage, ((batteryLevel.voltage ?: 0.0) * 1000).roundToInt())

        fun getReservoirLevel(rh: ResourceHelper): String = rh.gs(R.string.overview_pump_reservoir, reservoirLevel)

        fun getTBR(rh: ResourceHelper): String = if (tbr != null) {
            val diff = tbr.remainingMinutes
            val value = if (tbr.isAbsolute) tbr.rate else tbr.percentage
            if (diff >= 60)
                rh.gs(
                    if (tbr.isAbsolute)
                        R.string.overview_pump_tempbasal_h
                    else
                        R.string.overview_pump_tempbasal_percentage_h,
                    value, diff / 60, diff % 60
                )
            else
                rh.gs(
                    if (tbr.isAbsolute)
                        R.string.overview_pump_tempbasal
                    else
                        R.string.overview_pump_tempbasal_percentage,
                    value, diff
                )
        } else "-"

        fun getBasal(rh: ResourceHelper): String = if (basal != null) {
            rh.gs(R.string.overview_pump_basal, basal.rate)
        } else "-"
    }

    data class StatusUpdate(
        val changes: List<Update>,
        val previous: PumpStatus?,
        val current: PumpStatus,
    )
}
