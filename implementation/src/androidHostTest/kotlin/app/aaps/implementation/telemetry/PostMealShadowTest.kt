package app.aaps.implementation.telemetry

import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.Predictions
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.telemetry.ApsTelemetryFields
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.exp

class PostMealShadowTelemetryTest : TestBaseWithProfile() {
    @Test fun resultSerializerFeedsTheObserverWithoutModifyingTheApsResult() {
        val t = 1_800_000_000_000L
        val original = RT(algorithm = APSResult.Algorithm.SMB, runningDynamicIsf = false,
                          timestamp = t + 5_000, eventualBG = 130.0, predBGs = Predictions(COB = List(13) { 120 }))
        val res = apsResultProvider().with(original)
        res.glucoseStatus = GlucoseStatusSMB(glucose = 150.0, date = t)
        res.mealData = MealData(carbs = 20.0, mealCOB = 9.0, lastCarbTime = t - 60_000L)
        val inputs = ApsTelemetryFields.inputs(res)
        val decision = ApsTelemetryFields.decision(res)
        val shadow = checkNotNull(PostMealShadow.estimate(inputs, decision))
        decision.put("postMealShadow", shadow)
        val copy = TelemetrySanitizer.clean(decision)
        assertThat(copy.getJSONObject("postMealShadow").getDouble("m60")).isEqualTo(135.0)
        assertThat(copy.getJSONObject("predictions").getJSONArray("COB").getInt(12)).isEqualTo(120)
        assertThat(ApsTelemetryFields.decision(res).has("postMealShadow")).isFalse()
        assertThat(original.units).isNull()
    }
}

class PostMealShadowTest {
    @TempDir lateinit var dir: File
    private val t = 1_800_000_000_000L
    private val minute = 60_000L

    private fun input() = JSONObject().put("algorithm", "SMB").put("rawBgTimestamp", t)
        .put("decisionTimestamp", t + 5_000L).put("lastCarbTimestamp", t - minute)
        .put("glucoseMgdl", 150).put("delta", 8).put("shortAvgDelta", 6).put("cob", 20)

    private fun decision(n: Int = 13, base: Int = 120) = JSONObject().put("algorithm", "SMB")
        .put("rawBgTimestamp", t).put("decisionTimestamp", t + 5_000L).put("stoppedEarly", false)
        .put("predictions", JSONObject().put("COB", JSONArray(List(n) { base })).put("UAM", JSONArray(List(13) { 160 })))

    @Test fun onlyUsesCapturedInputsAndLeavesBothSnapshotsUnchanged() {
        val i = input()
        val d = decision()
        val before = i.toString() to d.toString()
        val result = checkNotNull(PostMealShadow.estimate(i, d))
        assertThat(i.toString() to d.toString()).isEqualTo(before)
        assertThat(result.getBoolean("usedForDosing")).isFalse()
        assertThat(result.getString("source")).isEqualTo("COB")
        for (m in listOf(15, 30, 60)) {
            assertThat(result.getDouble("m$m")).isWithin(1e-8).of(135 + 9 * (1 - exp(-m / 15.0)))
        }
        // Future outcomes, dose and the protective minimum are never model inputs.
        d.put("smbRequested", 5).put("minPredBgMgdl", 45).put("actual", 65)
        assertThat(PostMealShadow.estimate(i, d).toString()).isEqualTo(result.toString())
    }

    @Test fun zeroCobUsesOnlyAvailableUamAndLabelsIt() {
        val i = input().put("cob", 0)
        val d = decision()
        val result = checkNotNull(PostMealShadow.estimate(i, d))
        assertThat(result.getString("source")).isEqualTo("UAM")
        assertThat(result.getDouble("m30")).isGreaterThan(155.0)
        d.getJSONObject("predictions").remove("UAM")
        assertThat(PostMealShadow.estimate(i, d)).isNull()
    }

    @Test fun noPaddingOrSubstitutionOfMissingScenarioPoints() {
        val d = decision(7)
        val r = checkNotNull(PostMealShadow.estimate(input(), d))
        assertThat(r.has("m60")).isFalse()
        assertThat(r.has("m30")).isTrue()
        d.getJSONObject("predictions").getJSONArray("COB").put(3, 500).put(6, "130")
        assertThat(PostMealShadow.estimate(input(), d)).isNull()
    }

    @Test fun oppositeTrendsCancelAndDeclinesStayNegative() {
        val x = input().put("shortAvgDelta", -3)
        assertThat(PostMealShadow.estimate(x, decision())!!.getDouble("m30")).isEqualTo(135.0)
        x.put("delta", -9)
        assertThat(PostMealShadow.estimate(x, decision())!!.getDouble("m30")).isLessThan(135.0)
    }

    @Test fun aLowReferencePointCannotBeRaisedByAPositiveTrend() {
        assertThat(PostMealShadow.estimate(input(), decision(base = 63))!!.getDouble("m60")).isEqualTo(63.0)
    }

    @Test fun stoppedOtherOrMismatchedCalculationsAreNeverPaired() {
        for ((key, value) in listOf("algorithm" to "AMA", "stoppedEarly" to true,
                                    "decisionTimestamp" to t, "rawBgTimestamp" to t - minute)) {
            assertThat(PostMealShadow.estimate(input(), decision().put(key, value))).isNull()
        }
        assertThat(PostMealShadow.estimate(input().put("algorithm", "AMA"), decision())).isNull()
        assertThat(PostMealShadow.estimate(input(), decision().also { it.remove("stoppedEarly") })).isNull()
    }

    @Test fun futureOrOldInputsAreRejectedAtTheBoundary() {
        for (offset in listOf(-1L, 90_001L)) {
            assertThat(PostMealShadow.estimate(input().put("decisionTimestamp", t + offset),
                                               decision().put("decisionTimestamp", t + offset))).isNull()
        }
        val at = t + 5_000
        for (time in listOf(0L, at + 1, at - 240 * minute - 1))
            assertThat(PostMealShadow.estimate(input().put("lastCarbTimestamp", time), decision())).isNull()
        assertThat(PostMealShadow.estimate(input().put("lastCarbTimestamp", at - 240 * minute), decision())).isNotNull()
    }

    @Test fun invalidOrMissingNumbersAreNotZeroes() {
        for (k in listOf("glucoseMgdl", "cob", "shortAvgDelta", "delta", "lastCarbTimestamp")) {
            assertThat(PostMealShadow.estimate(input().put(k, JSONObject.NULL), decision())).isNull()
        }
        assertThat(PostMealShadow.estimate(input().put("cob", -0.5), decision())).isNull()
        assertThat(PostMealShadow.estimate(input().put("glucoseMgdl", 999), decision())).isNull()
    }

    @Test fun onlyValidatedShadowFieldsSurviveExport() {
        val j = checkNotNull(PostMealShadow.estimate(input(), decision()))
        val replay = PostMealShadow.read(TelemetrySanitizer.clean(j.put("replayed", true)))!!
        assertThat(replay.origin).isEqualTo("REPLAY")
        assertThat(replay.age).isEqualTo(1)
        assertThat(replay.values[0]).isEqualTo(j.getDouble("m15"))
        for ((k, v) in listOf("usedForDosing" to true, "source" to "bad,text", "revision" to 99, "carbAgeMinutes" to -1)) {
            assertThat(PostMealShadow.read(JSONObject(j.toString()).put(k, v))).isNull()
        }
    }

    @Test fun fullExportScoresOnlyObservedTargetsFromTheOriginalAttempt() {
        var now = t
        val archive = File(dir, "shadow.zip")
        val store = TherapyTelemetryStore(File(dir, "logs"), "fixture", { now }, { (now - t) * 1_000_000L })
        fun sample() {
            store.append("CGM", JSONObject().put("glucoseMgdl", 150).put("rawBgTimestamp", now).put("sourceSensor", "TEST"))
        }
        sample()
        now += 5_000L
        val original = decision()
        val shadow = PostMealShadow.estimate(input(), original)!!
        store.append("APS_DECISION", original.put("postMealShadow", shadow))
        now += 10_000
        store.append("APS_DECISION", decision(base = 90).put("decisionTimestamp", now))
        for (m in 1..15) {
            now = t + m * minute
            sample()
        }
        store.export(archive, t, now, minute)
        store.close()
        ZipFile(archive).use { zip ->
            val text = zip.getInputStream(zip.getEntry("therapy-forecast.csv")).bufferedReader().readLines()
            val rows = text.drop(1).map { text.first().split(',').zip(it.split(',')).toMap() }
            assertThat(rows[0]["shadow_origin"]).isEqualTo("RECORDED")
            assertThat(rows[0]["shadow_source"]).isEqualTo("COB")
            assertThat(rows[0]["attempts"]).isEqualTo("2")
            assertThat(rows[0].getValue("shadow_error_mgdl").toDouble()).isWithin(1e-8).of(150 - shadow.getDouble("m15"))
            assertThat(rows[2]["status"]).isEqualTo("PENDING")
            assertThat(rows[2]["shadow_mgdl"]).isNotEmpty()
            assertThat(rows[2]["shadow_error_mgdl"]).isEmpty()
        }
    }
}
