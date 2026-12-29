package app.aaps.wear

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SensorTimeTest {
    @Test fun batchedSampleUsesWatchEventTime() {
        assertEquals(85000L, sensorWallTime(1_000_000_000L,16_000_000_000L,100000L))
        assertEquals(0L, sensorWallTime(0L,10L,100000L))
        assertEquals(0L, sensorWallTime(20L,10L,100000L))
    }
}
