package app.aaps.core.data.diagnostics

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class EnergyRuntimeCountersTest {
    @Test fun exportCapturesAStableWindowAndDoesNotMutateTheLiveRing() {
        val key = "test.observation"
        repeat(2048) { EnergyRuntimeCounters.duration(key, (2047 - it).toLong()) }
        val a = EnergyRuntimeCounters.snapshot()
        EnergyRuntimeCounters.add(key, 2)
        EnergyRuntimeCounters.duration(key, 0)
        val b = EnergyRuntimeCounters.snapshot()
        fun window(data: Map<String,Any>) = (data["durations"] as Map<*,*>)[key] as Map<*,*>
        assertNotNull(a["intervalId"])
        assertEquals(a["intervalId"], b["intervalId"])
        assertEquals(2048L, window(a)["count"])
        assertEquals(2049L, window(b)["count"])
        assertEquals(2048, window(b)["windowSamples"])
        assertEquals(1023L, window(a)["p50Ms"])
        assertEquals(1022L, window(b)["p50Ms"])
        assertEquals(2047L, window(b)["maxMs"])
        assertNull((a["counters"] as Map<*,*>)[key])
        assertEquals(2L,(b["counters"] as Map<*,*>)[key])
    }
}
