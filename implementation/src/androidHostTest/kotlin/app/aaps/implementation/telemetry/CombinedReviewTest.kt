package app.aaps.implementation.telemetry

import app.aaps.core.interfaces.telemetry.BatteryObservation
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.telemetry.ReviewFiles
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipFile

class CombinedReviewTest {
    @TempDir lateinit var dir: File
    private val t = 1_800_000_000_000L

    @Test fun oldWearPeersNeverInventAnObservationTimeOrSixCopiesOfSteps() {
        val pulse = EventData.ActionHeartRate(60_000, t, 82.0, "private watch name")
        val sample = unclockedWearSample(pulse, t + 5)!!
        assertEquals("NO_SAMPLE_TIME", sample.getString("activityState"))
        assertFalse(sample.has("eventTimestamp"))
        assertFalse(sample.getBoolean("usedForDosing"))
        assertFalse(sample.toString().contains(pulse.device))
        assertNull(unclockedWearSample(pulse.copy(lastSampleAt = t - 180_000), t))
        val rows = listOf(5, 10, 15, 30, 60, 180).mapNotNull { minutes ->
            unclockedWearSample(EventData.ActionStepsRate(minutes * 60_000L, t, 12, 24, 30, 50, 100, 200, "watch"), t + 8)
        }
        assertEquals(12, rows.single().getInt("stepsPrevious5m"))
        assertFalse(rows.single().has("eventTimestamp"))
    }

    @Test fun oneArchiveIncludesOnlySelectedDatesAndKeepsTheOriginalForecastAndIntegrityFields() {
        val id = "11b9bf41-38bf-48c8-8ba3-a40920d07ff7"
        val store = TherapyTelemetryStore(File(dir, "root"), "test", { t })
        fun record(type: String, data: JSONObject, offset: Long = 0) = store.append(type, data, observedUtc = t + offset)
        record("ENERGY", JSONObject().put("source", "PHONE").put("percent", 91), -120_000L)
        record("ACTIVITY", JSONObject().put("source", "WEAR_SHADOW").put("activityState", "USER_LABEL")
            .put("outcome", "MISSED").put("usedForDosing", false))
        record("ACTIVITY", JSONObject().put("source", "SAMSUNG_HEALTH").put("activityState", "HISTORY_WINDOW")
            .put("steps", 250).put("bpm", 87).put("windowMs", 1_800_000))
        record("ENERGY", BatteryObservation.Level(69, false, false).json("PHONE", t)
            .put("runtime", JSONObject().put("intervalId", id).put("elapsedMs", 1700)
                .put("counters", JSONObject().put("wear.tx.bytes", 234))))
        record("ENERGY", BatteryObservation.watch(BatteryObservation.packet(
            BatteryObservation.Level(74, false, false), t, true, true), t)!!)
        record("CGM_STAGE", JSONObject().put("stage", "RECEIVED").put("rawBgTimestamp", t)
            .put("sentAt", t + 2).put("receivedAt", t + 9), 10)
        record("CGM", JSONObject().put("rawBgTimestamp", t).put("glucoseMgdl", 124), 18)
        record("CGM_STAGE", JSONObject().put("stage", "GRID").put("rawBgTimestamp", t-180_000)
            .put("glucoseMgdl", 132).put("smoothed", true), 5022)
        record("APS_INPUT", JSONObject().put("decisionTimestamp", t+5010).put("rawBgTimestamp", t-180_000), 5023)
        val output = File(dir, "review.zip")
        val review = ReviewFiles("recorded_utc,tag\r\n2027-01-15T08:00:00Z,WITH_FOOD\r\n", "heartbeat_ms,result\n$t,BASELINE\n")
        val summary = store.export(output, t, t + 60_000L, 60_000L, review = review)
        ZipFile(output).use { zip ->
            fun content(name: String) = zip.getInputStream(zip.getEntry(name)).bufferedReader().use { it.readText() }
            val files = zip.entries().asSequence().map { it.name }.toSet()
            assertEquals(files - "manifest.json", summary.getJSONObject("fileSha256").keys().asSequence().toSet())
            assertEquals(review.meals, content("aaps-meals.csv"))
            assertEquals(review.apex, content("apex-v4-shadow.csv"))
            assertTrue(content("activity.csv").contains("MISSED"))
            assertTrue(content("activity.csv").contains("SAMSUNG_HEALTH"))
            assertTrue(content("battery.csv").contains("WEAR,$t,74,false,false,true,true"))
            assertFalse(content("battery.csv").contains(",91,"))
            assertTrue(content("energy-runtime.jsonl").contains(id))
            assertTrue(content("energy-runtime.jsonl").contains("wear.tx.bytes"))
            assertTrue("therapy-forecast.csv" in files)
            val stages = content("cgm-timing.csv").lineSequence().drop(1).filter { it.isNotBlank() }.map { it.split(',') }.toList()
            assertEquals(listOf("RECEIVED", "STORED", "GRID", "APS_INPUT"), stages.map { it[1] })
            assertEquals(listOf("9", "18", "185022", "185010"), stages.map { it[8] })
            assertEquals(1, summary.getInt("actualCgmCount"))
        }
        store.close()
    }

    @Test fun optionalDataIsExplicitAndCanNeverSupplyAnArbitraryArchivePath() {
        val store = TherapyTelemetryStore(File(dir, "empty"), "test", { t })
        val target = File(dir, "empty.zip")
        val meta = store.export(target, t - 60_000, t, review = ReviewFiles(missingMeals = true))
        assertEquals("ERROR", meta.getJSONObject("review").getString("meals"))
        assertEquals("NO_LOCAL_ROWS", meta.getJSONObject("review").getString("apexV4"))
        ZipFile(target).use {
            assertNull(it.getEntry("apex-v4-shadow.csv"))
            assertNull(it.getEntry("aaps-meals.csv"))
            assertNotNull(it.getEntry("manifest.json"))
        }
        store.close()
    }

    @Test fun watchPacketsHaveStrictLengthBoundsClockAndCadence() {
        val level = BatteryObservation.Level(76, false, false)
        val packet = BatteryObservation.packet(level, t, true, false)
        assertEquals(76, BatteryObservation.watch(packet, t)!!.getInt("percent"))
        assertNull(BatteryObservation.watch(packet.copyOf(12), t))
        assertNull(BatteryObservation.watch(packet.copyOf(14), t))
        assertNull(BatteryObservation.watch(packet, t - 60_001))
        assertNull(BatteryObservation.watch(packet, t + 900_001))
        for (i in 8..12) assertNull(BatteryObservation.watch(packet.clone().also { it[i] = 127 }, t))
        val throttle = BatteryObservation()
        assertTrue(throttle.due(1200))
        repeat(400) { assertFalse(throttle.due(1201L + it)) }
        assertFalse(throttle.due(901199))
        assertTrue(throttle.due(901200))
    }
}
