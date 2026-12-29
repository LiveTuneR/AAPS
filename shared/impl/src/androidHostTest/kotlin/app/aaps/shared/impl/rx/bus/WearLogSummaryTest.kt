package app.aaps.shared.impl.rx.bus

import app.aaps.core.interfaces.rx.events.EventMobileToWear
import app.aaps.core.interfaces.rx.events.EventMobileToWearWatchface
import app.aaps.core.interfaces.rx.weardata.EventData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WearLogSummaryTest {
    @Test fun graphsAndWatchFaceBytesDoNotExpandInEitherDirection() {
        val point = EventData.SingleBg(0, 100000L, sgvString = "not-for-logs", sgv = 111.0, high = 180.0, low = 70.0)
        val frame = EventData.GraphData(ArrayList(List(408) { point }))
        assertEquals("GraphData(points=408)", frame.logSummary())
        assertEquals("MobileToWear(GraphData(points=408))", EventMobileToWear(frame).logSummary())
        assertEquals("WatchFace(bytes=131072)", EventMobileToWearWatchface(ByteArray(131072)).logSummary())
        assertEquals("SingleBg", point.logSummary())
    }
}
