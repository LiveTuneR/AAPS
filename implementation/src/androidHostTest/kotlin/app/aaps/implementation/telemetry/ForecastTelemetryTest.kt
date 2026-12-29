package app.aaps.implementation.telemetry

import app.aaps.core.interfaces.aps.*
import app.aaps.core.interfaces.telemetry.ApsTelemetryFields
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.json.JSONObject
import java.io.File
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class ForecastTelemetryTest {
    @Test fun directSamplesDoNotOverwriteTheLastWorkoutState(@TempDir temp: File) {
        val summary = TherapyMinuteSummary()
        fun activity(source: String, state: String) {
            val observation = JSONObject().put("source", source).put("activityState", state)
            summary.accept(JSONObject().put("type", "ACTIVITY").put("data", TelemetrySanitizer.clean(observation)))
        }
        fun cgm(t: Long) = summary.accept(JSONObject().put("type", "CGM")
            .put("data", JSONObject().put("rawBgTimestamp", t).put("glucoseMgdl", 110)))
        activity("WEAR_DIRECT", "HEART_SAMPLE")
        cgm(60000)
        activity("HEALTH_CONNECT", "WALKING")
        activity("WEAR_DIRECT", "STEP_OBSERVED")
        cgm(120000)
        val out = File(temp, "summary.csv")
        summary.write(out, 0, 120000)
        val rows = out.readLines().map { it.split(',') }
        val index = rows.first().indexOf("activity_state")
        assertThat(rows[1][index]).isEmpty()
        assertThat(rows[2][index]).isEqualTo("\"WALKING\"")
    }

    @Test fun eligibilityIsNotAPumpReceipt() {
        val res = mock<APSResult>()
        val raw = RT(runningDynamicIsf = false)
        whenever(res.algorithm).thenReturn(APSResult.Algorithm.SMB)
        whenever(res.rawData()).thenReturn(raw)
        assertThat(ApsTelemetryFields.decision(res).isNull("smbEligible")).isTrue()
        raw.smbObservation = SmbObservation(80.0,95.0,true,intervalWaiting=true)
        val snapshot = ApsTelemetryFields.decision(res).getJSONObject("decisionSnapshot")
        assertThat(snapshot.getDouble("minPredBgMgdl")).isEqualTo(80.0)
        assertThat(snapshot.getDouble("minGuardBgMgdl")).isEqualTo(95.0)
        assertThat(snapshot.getBoolean("intervalWaiting")).isTrue()
        assertThat(snapshot.has("delivered")).isFalse()
        whenever(res.stoppedEarly).thenReturn(true)
        assertThat(ApsTelemetryFields.decision(res).isNull("smbWaiting")).isTrue()
    }

    @Test fun windowReviewIsTransientAndPresentOnlyOnTheMatchingSuccessfulRun() {
        val res = mock<APSResult>()
        whenever(res.algorithm).thenReturn(APSResult.Algorithm.SMB)
        whenever(res.date).thenReturn(600_000L)
        val autosens = AutosensResult(ratio = 0.97)
        whenever(res.autosensResult).thenReturn(autosens)
        val before = kotlinx.serialization.json.Json.encodeToString(AutosensResult.serializer(), autosens)
        assertThat(ApsTelemetryFields.inputs(res).has("oref1WindowShadow")).isFalse()
        val review = OrefWindowReview(590_000L, 310, 9, 8, OrefMedianReview(102, 96, 1.0, 0.75), null)
        autosens.windowReview = review
        val input = TelemetrySanitizer.clean(ApsTelemetryFields.inputs(res))
        assertThat(input.getDouble("autosensRatio")).isEqualTo(0.97)
        val shadow = input.getJSONObject("oref1WindowShadow")
        assertThat(shadow.getBoolean("usedForDosing")).isFalse()
        assertThat(shadow.getJSONObject("eightHours").getInt("count")).isEqualTo(102)
        assertThat(shadow.getJSONObject("eightHours").getDouble("boundedMedian")).isEqualTo(0.75)
        assertThat(shadow.has("day")).isFalse()
        assertThat(kotlinx.serialization.json.Json.encodeToString(AutosensResult.serializer(), autosens)).isEqualTo(before)
        autosens.windowReview = review.copy(at = 700_000L)
        assertThat(ApsTelemetryFields.inputs(res).has("oref1WindowShadow")).isFalse()
        autosens.windowReview = review
        whenever(res.stoppedEarly).thenReturn(true)
        assertThat(ApsTelemetryFields.inputs(res).has("oref1WindowShadow")).isFalse()
    }

    @Test fun observedMealTimeNeverChangesSerializedAlgorithmData() {
        val res = mock<APSResult>()
        whenever(res.algorithm).thenReturn(APSResult.Algorithm.SMB)
        whenever(res.date).thenReturn(600_000L)
        val glucose = mock<GlucoseStatus>()
        whenever(glucose.date).thenReturn(590_000L)
        whenever(res.glucoseStatus).thenReturn(glucose)
        val meal = MealData(carbs = 20.0)
        whenever(res.mealData).thenReturn(meal)
        val first = ApsTelemetryFields.inputs(res)
        assertThat(first.isNull("cobRowTimestamp")).isTrue()
        meal.cobRowAt = 350_000L
        val observed = TelemetrySanitizer.clean(ApsTelemetryFields.inputs(res))
        assertThat(observed.getLong("cobRowTimestamp")).isEqualTo(350_000L)
        assertThat(observed.getLong("cgmMinusCobRowMs")).isEqualTo(240_000L)
        assertThat(observed.getJSONObject("meal").toString()).isEqualTo(first.getJSONObject("meal").toString())
        assertThat(meal).isEqualTo(MealData(carbs = 20.0))
    }
}
