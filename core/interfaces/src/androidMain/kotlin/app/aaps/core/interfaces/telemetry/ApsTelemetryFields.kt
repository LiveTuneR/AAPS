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
        return JSONObject().put("algorithm",result.algorithm.name).put("rawBgTimestamp",result.glucoseStatus?.date ?: JSONObject.NULL)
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
    }

    fun decision(result: APSResult): JSONObject {
        val rt=result.rawData() as? RT
        // The upstream result does not expose an eligibility trace or a delivery receipt.
        val snapshot = JSONObject().put("algorithm",result.algorithm.name)
            .put("dynamicIsf",rt?.runningDynamicIsf ?: JSONObject.NULL)
            .put("eventualBgMgdl",rt?.eventualBG ?: JSONObject.NULL)
            .put("requestedSmbU",result.smb)
            .put("requestedTbrUph",result.rate)
            .put("requestedTbrMinutes",result.duration)
            .put("source","APS_RESULT")
        return JSONObject().put("algorithm",result.algorithm.name).put("decisionTimestamp",result.date)
            .put("rawBgTimestamp",result.glucoseStatus?.date ?: JSONObject.NULL).put("smbRequested",result.smb)
            .put("tbrRequested",result.rate).put("durationMinutes",result.duration).put("insulinReq",rt?.insulinReq ?: JSONObject.NULL)
            .put("smbEligible",JSONObject.NULL).put("smbWaiting",JSONObject.NULL)
            .put("zeroTempEquivalentMinutes",JSONObject.NULL)
            .put("decisionSnapshot",snapshot).put("stoppedEarly",result.stoppedEarly)
            .put("predictions",encoded(Predictions.serializer(),rt?.predBGs))
    }
}
