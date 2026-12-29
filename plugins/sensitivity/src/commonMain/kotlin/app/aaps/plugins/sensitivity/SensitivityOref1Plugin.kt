package app.aaps.plugins.sensitivity

import app.aaps.core.data.model.PS
import app.aaps.core.data.model.TE
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.time.SystemTimeZone
import app.aaps.core.interfaces.aps.AutosensDataStore
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.OrefMedianReview
import app.aaps.core.interfaces.aps.OrefWindowReview
import app.aaps.core.interfaces.aps.Sensitivity.SensitivityType
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.constraints.PluginConstraints
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.MidnightTime
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.icons.IcAs
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.core.utils.Percentile
import app.aaps.plugins.sensitivity.extensions.isPSEvent5minBack
import app.aaps.plugins.sensitivity.extensions.isTherapyEventEvent5minBack
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlin.math.roundToInt
import dev.zacsweers.metro.IntKey as MetroIntKey

@Inject
@SingleIn(AppScope::class)
// Bound as PluginBase, not implicitly: the class has more than one supertype, so Metro cannot pick
// one. The plugin list wants PluginBase.
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@MetroIntKey(120)
class SensitivityOref1Plugin(
    aapsLogger: AAPSLogger,
    override val rh: TextResolver,
    preferences: Preferences,
    private val dateUtil: DateUtil,
    notificationManager: NotificationManager
) : AbstractSensitivityPlugin(
    PluginDescription()
        .mainType(PluginType.SENSITIVITY)
        .icon(IcAs)
        .pluginName(SensitivityStrings.sensitivity_oref1)
        .description(SensitivityStrings.description_sensitivity_oref1)
        // No enableByDefault: .setDefault() already covers a fresh install. loadPref enables nothing,
        // then verifySelectionInCategories finds no enabled SENSITIVITY plugin and elects this one.
        .setDefault(),
    aapsLogger, rh, preferences, notificationManager
), PluginConstraints {

    override fun detectSensitivity(
        ads: AutosensDataStore,
        fromTime: Long,
        toTime: Long,
        profile: EffectiveProfile?,
        siteChanges: List<TE>,
        profileSwitches: List<PS>
    ): AutosensResult {
        if (profile == null) {
            aapsLogger.error("No profile")
            return AutosensResult()
        }
        val table = ads.autosensDataTable
        if (table.size() < 4) {
            aapsLogger.debug(LTag.AUTOSENS, "No autosens data available. lastDataTime=" + ads.lastDataTime(dateUtil))
            return AutosensResult()
        }

        // the current
        val current = ads.getAutosensDataAtTime(toTime) // this is running inside lock already
        if (current == null) {
            aapsLogger.debug(LTag.AUTOSENS, "No autosens data available. toTime: " + dateUtil.dateAndTimeString(toTime) + " lastDataTime: " + ads.lastDataTime(dateUtil))
            return AutosensResult()
        }
        val deviationsHour = listOf(ArrayDeque<Double>(), ArrayDeque<Double>())
        val pastSensitivity = StringBuilder()
        val sensResultArray = mutableListOf("", "")
        val ratioArray = mutableListOf(0.0, 0.0)
        val deviationCategory = listOf(96.0, 288.0)
        val ratioLimitArray = mutableListOf("", "")
        val hoursDetection = listOf(8.0, 24.0)
        // The workflow stores each row under its time. Never walk the history before the
        // requested window or the unfinished tail. Both windows use the same event markers.
        val start = firstIndexAtOrAfter(table, fromTime)
        var index = start
        var irregular = 0
        val zone = SystemTimeZone.current()
        while (index < table.size()) {
            val row = table.valueAt(index)
            if (row.time > toTime) break
            if (index > start && row.time - table.keyAt(index - 1) != 300_000L) irregular++
            val siteChange = siteChanges.isTherapyEventEvent5minBack(row.time)
            val profileChange = profileSwitches.isPSEvent5minBack(row.time)
            if (siteChange) pastSensitivity.append("(SITECHANGE)")
            if (profileChange) pastSensitivity.append("(PROFILESWITCH)")
            val deviation = if (row.bg < 80 && row.deviation > 0) 0.0 else row.deviation
            for (window in deviationsHour.indices) {
                val values = deviationsHour[window]
                if (siteChange || profileChange) values.clear()
                if (row.validDeviation && row.time > toTime - hoursDetection[window] * 60 * 60 * 1000L) values.add(deviation)
                if (row.extraDeviation.isNotEmpty()) values.addAll(row.extraDeviation)
                // Preserve upstream's single removal for the actual calculation. Compare the
                // bounded tail separately, only when an ordinary and neutral sample overflow it.
                if (values.size > deviationCategory[window]) values.removeFirst()
            }
            pastSensitivity.append(row.pastSensitivity)
            val seconds = MidnightTime.secondsFromMidnight(row.time, zone)
            if (seconds % 3600 < 2.5 * 60 || seconds % 3600 > 57.5 * 60) {
                pastSensitivity.append("(").append((seconds / 3600.0).roundToInt()).append(")")
            }
            index++
        }

        // when we have less than 8h/24 worth of deviation data, add up to 90m of zero deviations
        // this dampens any large sensitivity changes detected based on too little data, without ignoring them completely
        for (i in deviationsHour.indices) {
            val deviations = deviationsHour[i]
            aapsLogger.debug(LTag.AUTOSENS, "Using most recent " + deviations.size + " deviations")
            if (deviations.size < deviationCategory[i]) {
                val pad = ((1 - deviations.size.toDouble() / deviationCategory[i]) * 18).roundToInt()
                aapsLogger.debug(LTag.AUTOSENS, "Adding $pad more zero deviations")
                (0 until pad).forEach {
                    deviations.add(0.0)
                }
            }
        }
        val reviews = arrayOfNulls<OrefMedianReview>(2)
        var hourUsed = 0
        val sens = current.sens
        val maxDailyBasal = profile.getMaxDailyBasal()
        while (hourUsed < deviationsHour.size) {
            val deviationsArray = deviationsHour[hourUsed]
            var sensResult = "(8 hours) "
            if (hourUsed == 1) sensResult = "(24 hours) "
            val ratioLimit = ""
            val deviations = deviationsArray.toDoubleArray()
            aapsLogger.debug(LTag.AUTOSENS) { "Records: $index   $pastSensitivity" }
            deviations.sort()
            // the median is used for both the sensitive and resistant thresholds (as in oref0 autosens)
            val median = Percentile.percentile(deviations, 0.50)
            val capacity = deviationCategory[hourUsed].toInt()
            if (deviations.size > capacity && median.isFinite()) {
                // Work from the time-ordered deque. Taking a tail of the sorted array would
                // incorrectly discard the lowest values instead of the oldest observations.
                val tail = DoubleArray(capacity) { deviationsArray[deviationsArray.size - capacity + it] }
                tail.sort()
                val bounded = Percentile.percentile(tail, 0.50)
                if (bounded.isFinite()) reviews[hourUsed] = OrefMedianReview(deviations.size, capacity, median, bounded)
            }
            val ratio = checkedRatio(median, sens, maxDailyBasal) ?: return rejectInvalidInput()
            sensResult += when {
                median < 0 -> "Excess insulin sensitivity detected"
                median > 0 -> "Excess insulin resistance detected"
                else       -> "Sensitivity normal"
            }
            aapsLogger.debug(LTag.AUTOSENS, sensResult)

            //Update the data back to the parent
            sensResultArray[hourUsed] = sensResult
            ratioArray[hourUsed] = ratio
            ratioLimitArray[hourUsed] = ratioLimit
            hourUsed++
        }
        var key = 1
        val comparison = " 8 h ratio " + ratioArray[0] + " vs 24h ratio " + ratioArray[1]
        //use 24 hour ratio by default
        //if the 8 hour ratio is less than the 24 hour ratio, the 8 hour ratio is used
        if (ratioArray[0] < ratioArray[1]) {
            key = 0
        }
        val output = fillResult(ratioArray[key], current.cob, pastSensitivity.toString(), ratioLimitArray[key], sensResultArray[key] + comparison, deviationsHour[key].size)
        if (reviews[0] != null || reviews[1] != null) {
            output.windowReview = OrefWindowReview(toTime, index - start, irregular, hoursDetection[key].toInt(), reviews[0], reviews[1])
        }
        aapsLogger.debug(LTag.AUTOSENS) { "Sensitivity to: ${dateUtil.dateAndTimeString(toTime)} ratio: ${output.ratio} mealCOB: ${current.cob}" }
        return output
    }

    override fun maxAbsorptionHours(): Double = preferences.get(DoubleKey.AbsorptionCutOff)
    override val isMinCarbsAbsorptionDynamic: Boolean = false
    override val isOref1: Boolean = true

    override val id: SensitivityType
        get() = SensitivityType.SENSITIVITY_OREF1

    override fun isUAMEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        if (!isEnabled()) value.set(false, rh.gs(SensitivityStrings.uam_disabled_oref1_not_selected), this)
        return value
    }

    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "sensitivity_oref1_settings",
        title = SensitivityStrings.absorption_settings_title,
        items = listOf(
            DoubleKey.ApsSmbMin5MinCarbsImpact,
            DoubleKey.AbsorptionCutOff,
            PreferenceSubScreenDef(
                key = "absorption_oref1_advanced",
                title = CoreUiStrings.advanced_settings_title,
                items = listOf(
                    DoubleKey.AutosensMax,
                    DoubleKey.AutosensMin
                )
            )
        ),
        icon = pluginDescription.icon
    )
}
