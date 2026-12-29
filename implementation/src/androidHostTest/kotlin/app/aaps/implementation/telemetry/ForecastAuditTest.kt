package app.aaps.implementation.telemetry

import com.google.common.truth.Truth.assertThat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipFile

class ForecastAuditTest {
    @TempDir lateinit var dir: File
    private val t = 1_800_000_000_000L
    private val min = 60_000L
    private val audit = ForecastAudit()
    private fun bg(m: Int, g: Double = 145.0, src: String = "AIDEX") =
        JSONObject().put("rawBgTimestamp", t + m * min).put("glucoseMgdl", g).put("sourceSensor", src)
    private fun decision(offset: Long = 2_000, n: Int = 13, base: Int = 100) =
        JSONObject().put("algorithm", "SMB").put("rawBgTimestamp", t).put("decisionTimestamp", t + offset)
            .put("predictions", JSONObject().put("COB", JSONArray((0 until n).map { base + it }))
                .put("UAM", JSONArray(listOf(130,131,132,133))).put("IOB", JSONArray(listOf(125,125,124,122))))
    private fun add(type: String, data: JSONObject, session: String = "one") {
        audit.accept(JSONObject().put("type", type).put("sessionId", session).put("data", data))
    }
    private fun series() { for (m in 0..60) add("CGM", bg(m)) }
    private fun rows(end: Int = 60, cadence: Long = min): List<Map<String,String>> {
        val file = File(dir, "forecast.csv")
        audit.write(file, t, t + end * min, cadence)
        val lines = file.readLines()
        return lines.drop(1).map { line ->
            val columns = lines.first().split(',')
            assertThat(line.split(',')).hasSize(columns.size)
            columns.zip(line.split(',')).toMap()
        }
    }

    @Test fun firstDecisionPerSampleAndExactHorizonsOnly() {
        series()
        add("APS_DECISION", decision(28_000, base = 200))
        add("APS_DECISION", decision())
        add("APS_DECISION", decision(42_000, base = 160))
        val r = rows()
        assertThat(r.map { it["horizon_min"] }).containsExactly("15","30","60").inOrder()
        assertThat(r.map { it["cob_mgdl"] }).containsExactly("103","106","112").inOrder()
        assertThat(r.map { it["cob_error_mgdl"] }).containsExactly("42.0","39.0","33.0").inOrder()
        assertThat(r[0]["attempts"]).isEqualTo("3")
        assertThat(r[0]["uam_error_mgdl"]).isEqualTo("12.0")
        assertThat(r[1]["uam_error_mgdl"]).isEmpty()
        assertThat(r[2]["zt_mgdl"]).isEmpty()
    }

    @Test fun noExtrapolationOrBorrowingFromLaterReruns() {
        series()
        add("APS_DECISION", decision(n = 3))
        add("APS_DECISION", decision(40_000))
        assertThat(rows().first()["cob_mgdl"]).isEmpty()
        assertThat(rows(30).last()["status"]).isEqualTo("PENDING")
        assertThat(rows(30).last()["actual_mgdl"]).isEmpty()
    }

    @Test fun missingTargetAndInternalGapAreDifferent() {
        for (m in 0..60) if (m != 15) add("CGM", bg(m))
        add("APS_DECISION", decision())
        assertThat(rows().map { it["status"] }).containsExactly("MISSING_TARGET","GAP","GAP").inOrder()
        assertThat(rows().all { it["cob_error_mgdl"] == "" }).isTrue()
    }

    @Test fun noComparisonAcrossSwitchClockOrConflictingSample() {
        series()
        add("CGM", bg(15, 155.0))
        add("APS_DECISION", decision())
        assertThat(rows().first()["status"]).isEqualTo("CONFLICT")
        assertThat(rows().last()["status"]).isEqualTo("GAP")
    }

    @Test fun sensorSwitchAndClockChangeAreFlagged() {
        for (m in 0..60 step 5) add("CGM", bg(m, src = if (m < 30) "FIRST" else "OTHER"))
        add("APS_DECISION", decision())
        audit.accept(JSONObject().put("timestampUtc",t + 10 * min).put("type","CLOCK_CHANGE").put("data",JSONObject()))
        assertThat(rows(cadence=5 * min).map { it["status"] }).containsExactly("CLOCK_CHANGE","SOURCE_CHANGE","SOURCE_CHANGE").inOrder()
    }

    @Test fun realEventTimeAndLatestVersionDetermineContextWithoutInferringDelivery() {
        series()
        add("APS_DECISION",decision())
        fun event(type: String, at: Int, valid: Boolean = true, ver: Int = 0) {
            add("THERAPY_EVENT", JSONObject().put("type",type).put("version",ver).put("rowId",42)
                .put("eventTimestamp",t + at*min).put("isValid",valid).put("carbs",20).put("amountU",0.1))
        }
        event("NORMAL",0)
        event("CARBS",15)
        event("SMB",16)
        event("TBR",3)
        event("TBR",3,false,1)
        val first = rows().first()
        assertThat(first["later_normal_record"]).isEqualTo("0")
        assertThat(first["later_carbs_record"]).isEqualTo("1")
        assertThat(first["later_smb_record"]).isEqualTo("0")
        assertThat(first["later_tbr_record"]).isEqualTo("0")
        assertThat(rows()[1]["later_smb_record"]).isEqualTo("1")
    }

    @Test fun staleInputNeverBecomesAGoodForecastJustBecauseTheNextReadingMatches() {
        series()
        add("APS_DECISION",decision(91_000))
        assertThat(rows().all { it["status"]=="STALE_INPUT" && it["actual_mgdl"]=="" }).isTrue()
    }

    @Test fun ambiguousDuplicateIdentityCannotChooseTheSmallerError() {
        series()
        add("APS_DECISION",decision())
        add("APS_DECISION",decision(base=140))
        assertThat(rows().all { it["status"]=="REPEATED_IDENTITY" && it["cob_error_mgdl"]=="" }).isTrue()
    }

    @Test fun normalExportContainsHashedRetrospectiveFileWithoutClinicalIdentifiers() {
        var now = t
        val archive = File(dir,"audit.zip")
        val store = TherapyTelemetryStore(File(dir, "logs"),"fixture",{ now },{ (now - t) * 1_000_000L })
        store.append("CGM", bg(0))
        now += 2_000
        store.append("APS_DECISION", decision().put("reason","private-text"), correlationId = "private-key")
        for (m in 1..15) {
            now = t + m * min
            store.append("CGM", bg(m))
        }
        val manifest = store.export(archive,t,now,min)
        store.close()
        ZipFile(archive).use { zip ->
            val data = zip.getInputStream(zip.getEntry("therapy-forecast.csv")).bufferedReader().readText()
            assertThat(data).contains("OBSERVED,145.0,103,42.0")
            assertThat(data).doesNotContain("private")
            assertThat(manifest.getJSONObject("fileSha256").has("therapy-forecast.csv")).isTrue()
        }
    }
}
