package app.aaps.implementation.telemetry

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class TherapyMinuteDecisionTest {
    @TempDir lateinit var dir: File
    private val summary = TherapyMinuteSummary()
    private fun record(type: String, data: JSONObject, id: String = "one", session: String = "a", generation: Long = 1) {
        summary.accept(JSONObject().put("type", type).put("sessionId", session).put("correlationId", id)
            .put("generation", generation).put("data", data))
    }
    private fun sample() = record("CGM", JSONObject().put("rawBgTimestamp", 60000).put("glucoseMgdl", 144).put("displayUnits", "mmol"))
    private fun decision(id: String, amount: Double, gen: Long, session: String = "a") {
        record("APS_INPUT", JSONObject().put("rawBgTimestamp", 60000).put("glucoseMgdl", 141).put("iob", gen), id, session, gen)
        record("APS_DECISION", JSONObject().put("rawBgTimestamp", 60000).put("decisionTimestamp", 60000 + gen)
            .put("smbRequested", amount).put("decisionSnapshot", JSONObject().put("minPredBgMgdl", 80 + gen)), id, session, gen)
        record("CONSTRAINT", JSONObject().put("smbConstrained", amount), id, session, gen)
    }
    private fun receipt(id: String, amount: Double, session: String = "a") =
        record("PUMP_RESULT", JSONObject().put("commandType", "SMB").put("success", true).put("smbDelivered", amount), id, session)
    private fun read(detail: Boolean = false): List<Map<String, String>> {
        val main = File(dir, "minutes.csv")
        val attempts = File(dir, "attempts.csv")
        summary.write(main, 0, 90000, attempts)
        val lines = (if (detail) attempts else main).readLines()
        return lines.drop(1).map { line -> lines.first().split(',').zip(line.split(',').map { it.trim('"') }).toMap() }
    }

    @Test fun laterZeroRecalculationsDoNotReplaceAnEarlierSmbOrItsInputs() {
        sample()
        decision("one", .15, 1)
        record("SMB_REQUEST", JSONObject().put("smbRequested", .15))
        record("PUMP_RESULT", JSONObject().put("commandType", "SMB_BOLUS").put("reportedDeliveredU", .15))
        receipt("one", .15)
        decision("two", 0.0, 2)
        decision("three", 0.0, 3)
        val row = read().single()
        assertEquals("3", row["decision_count"])
        assertEquals("1", row["loop_generation"])
        assertEquals("1", row["iob"])
        assertEquals("81", row["min_pred_mgdl"])
        assertEquals("144", row["glucose_mgdl"])
        assertEquals("141", row["aps_glucose_mgdl"])
        for (k in listOf("smb_requested","smb_constrained","smb_delivered")) assertEquals(.15, row[k]!!.toDouble())
        val details = read(true)
        assertEquals(listOf("1","2","3"), details.map { it["attempt"] })
        assertEquals(listOf("REPORTED","DECISION","DECISION"), details.map { it["smb_evidence"] })
        assertTrue(details.drop(1).all { it["smb_delivered"].isNullOrEmpty() })
    }

    @Test fun twoIndependentReceiptsAreKeptSeparateEvenWithSameIdAcrossSessions() {
        sample()
        decision("one", .15, 1)
        decision("one", .25, 2, "b")
        receipt("one", .25, "b")
        receipt("one", .15)
        assertEquals("MULTIPLE", read().single()["smb_evidence"])
        assertEquals("", read().single()["smb_delivered"])
        assertEquals(listOf(.15, .25), read(true).map { it["smb_delivered"]!!.toDouble() })
    }

    @Test fun aFailedDefaultZeroCannotBeTreatedAsAReceipt() {
        sample()
        decision("one", .15, 1)
        record("PUMP_RESULT", JSONObject().put("commandType","SMB").put("success",false).put("smbDelivered",0))
        receipt("unrelated",.2)
        receipt("one",.3,"other")
        val row = read().single()
        assertEquals("UNRESOLVED", row["smb_evidence"])
        assertEquals("", row["smb_delivered"])
    }

    @Test fun conflictingRepliesAndDuplicateOperationsAreNotAddedOrOverwritten() {
        sample()
        decision("one", .15, 1)
        receipt("one", .15)
        receipt("one", .25)
        assertEquals("CONFLICT", read().single()["smb_evidence"])
        assertEquals("", read(true).single()["smb_delivered"])
    }

    @Test fun anUnobservedGlucoseDoesNotManufactureACgmSample() {
        decision("one", .1, 1)
        assertTrue(read().isEmpty())
        val detail = read(true).single()
        assertEquals("PROPOSED", detail["smb_evidence"])
        assertEquals("", detail["glucose_mgdl"])
        assertEquals("", detail["smb_delivered"])
    }
}
