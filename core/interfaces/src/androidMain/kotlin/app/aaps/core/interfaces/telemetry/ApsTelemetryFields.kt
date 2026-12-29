package app.aaps.core.interfaces.telemetry

import app.aaps.core.interfaces.aps.*
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

/** Only typed numerical algorithm inputs, never plugin object graphs or network payloads. */
object ApsTelemetryFields {
    private val json=Json { encodeDefaults=true; allowSpecialFloatingPointValues=true }
    private fun <T> encoded(serializer: KSerializer<T>,value: T?): Any = value?.let { JSONObject(json.encodeToString(serializer,it)) } ?: JSONObject.NULL

    fun inputs(result: APSResult): JSONObject {
        val timing = result.mealInputTiming()
        return JSONObject().put("algorithm",result.algorithm.name).put("rawBgTimestamp",result.glucoseStatus?.date ?: JSONObject.NULL)
            .put("cobRowTimestamp", timing?.cobAt ?: JSONObject.NULL)
            .put("cgmMinusCobRowMs", timing?.differenceMs ?: JSONObject.NULL)
            .put("decisionTimestamp",result.date).put("glucoseMgdl",result.glucoseStatus?.glucose ?: JSONObject.NULL)
            .put("delta",result.glucoseStatus?.delta ?: JSONObject.NULL).put("shortAvgDelta",result.glucoseStatus?.shortAvgDelta ?: JSONObject.NULL)
            .put("longAvgDelta",result.glucoseStatus?.longAvgDelta ?: JSONObject.NULL).put("noise",result.glucoseStatus?.noise ?: JSONObject.NULL)
            .put("iob",result.iobData?.firstOrNull()?.iob ?: JSONObject.NULL).put("basalIob",result.iobData?.firstOrNull()?.basaliob ?: JSONObject.NULL)
            .put("bolusIob",JSONObject.NULL).put("insulinActivity",result.iobData?.firstOrNull()?.activity ?: JSONObject.NULL)
            .put("iobForecast",result.iobData?.let { values -> JSONArray().apply { values.forEach { put(encoded(IobTotal.serializer(),it)) } } } ?: JSONObject.NULL)
            .put("meal",encoded(MealData.serializer(),result.mealData)).put("cob",result.mealData?.mealCOB ?: JSONObject.NULL)
            .put("carbs",result.mealData?.carbs ?: JSONObject.NULL).put("lastCarbTimestamp",result.mealData?.lastCarbTime ?: JSONObject.NULL)
            .put("currentTemp",encoded(CurrentTemp.serializer(),result.currentTemp)).put("tbrRate",result.currentTemp?.rate ?: JSONObject.NULL)
            .put("tbrRemaining",result.currentTemp?.duration ?: JSONObject.NULL)
            .put("oapsProfile",encoded(OapsProfile.serializer(),result.oapsProfile))
            .put("autoIsfProfile",encoded(OapsProfileAutoIsf.serializer(),result.oapsProfileAutoIsf))
            .put("scheduledBasal",result.oapsProfile?.current_basal ?: result.oapsProfileAutoIsf?.current_basal ?: JSONObject.NULL)
            .put("target",result.targetBG).put("tempTarget",result.oapsProfile?.temptargetSet ?: result.oapsProfileAutoIsf?.temptargetSet ?: JSONObject.NULL)
            .put("cr",result.oapsProfile?.carb_ratio ?: result.oapsProfileAutoIsf?.carb_ratio ?: JSONObject.NULL)
            .put("profileIsf",result.oapsProfile?.sens ?: result.oapsProfileAutoIsf?.sens ?: JSONObject.NULL)
            .put("currentDynamicIsf",result.variableSens ?: JSONObject.NULL)
            .put("dosingIsf",JSONObject.NULL).put("futureIsf",JSONObject.NULL)
            .put("autosensRatio",result.autosensResult?.ratio ?: JSONObject.NULL)
            .apply {
                result.autosensResult?.windowReview?.takeIf { !result.stoppedEarly && it.at in 1..result.date }?.let {
                    put("oref1WindowShadow", JSONObject().put("usedForDosing", false)
                        .put("at", it.at).put("rows", it.rows).put("irregularIntervals", it.irregularIntervals)
                        .put("selectedHours", it.selectedHours)
                        .put("eightHours", it.eightHours?.reviewJson()).put("day", it.day?.reviewJson()))
                }
            }
    }

    private fun OrefMedianReview.reviewJson(): JSONObject = JSONObject()
        .put("count", count).put("capacity", capacity)
        .put("observedMedian", previousMedian).put("boundedMedian", boundedMedian)

    fun decision(result: APSResult): JSONObject {
        val rt=result.rawData() as? RT
        // Only a new, locally computed SMB result has this diagnostic snapshot. No delivery inference.
        val observed = rt?.smbObservation?.takeIf { result.algorithm == APSResult.Algorithm.SMB && !result.stoppedEarly }
        val snapshot = JSONObject().put("algorithm",result.algorithm.name)
            .put("dynamicIsf",rt?.runningDynamicIsf ?: JSONObject.NULL)
            .put("eventualBgMgdl",rt?.eventualBG ?: JSONObject.NULL)
            .put("requestedSmbU",result.smb)
            .put("requestedTbrUph",result.rate)
            .put("requestedTbrMinutes",result.duration)
            .put("source","APS_RESULT")
        observed?.let {
            snapshot.put("minPredBgMgdl",it.minimumMgdl.takeIf(Double::isFinite) ?: JSONObject.NULL)
                .put("minGuardBgMgdl",it.guardMgdl.takeIf(Double::isFinite) ?: JSONObject.NULL)
                .put("conditionEligible",it.eligibleAtStart)
                .put("intervalWaiting",it.intervalWaiting)
                .put("iobLimited",it.iobLimited || it.iobBlocked)
                .put("atSizeLimit",it.atSizeLimit && result.smb > 0.0)
                .put("belowStep",it.belowStep)
                .put("blockReason",when {
                    it.iobBlocked -> "IOB"
                    it.excessiveDelta -> "EXCESSIVE_DELTA"
                    it.preventedByForecast -> "PREDICTED_LOW"
                    else -> JSONObject.NULL
                })
        }
        return JSONObject().put("algorithm",result.algorithm.name).put("decisionTimestamp",result.date)
            .put("rawBgTimestamp",result.glucoseStatus?.date ?: JSONObject.NULL).put("smbRequested",result.smb)
            .put("tbrRequested",result.rate).put("durationMinutes",result.duration).put("insulinReq",rt?.insulinReq ?: JSONObject.NULL)
            .put("smbEligible",observed?.eligibleAtStart ?: JSONObject.NULL).put("smbWaiting",observed?.intervalWaiting ?: JSONObject.NULL)
            .put("zeroTempEquivalentMinutes",JSONObject.NULL)
            .put("decisionSnapshot",snapshot).put("stoppedEarly",result.stoppedEarly)
            .put("predictions",encoded(Predictions.serializer(),rt?.predBGs))
    }
}
