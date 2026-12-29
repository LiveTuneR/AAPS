package app.aaps.plugins.sync.wear.wearintegration

import app.aaps.core.interfaces.rx.weardata.EventData
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

internal class WearGraphDeliveryTest {
    private val cache = WearGraphDelivery()
    private val bg = EventData.SingleBg(0, 100000L, sgv = 111.0, high = 180.0, low = 70.0)
    private fun graph(point: EventData.SingleBg = bg) = EventData.GraphData(arrayListOf(point)).serialize()

    @Test fun deliverySuccessIsRequiredAndLateCallbacksCannotReviveOldGraphs() {
        val one = checkNotNull(cache.begin("a", graph(), 100L, true))
        val retry = checkNotNull(cache.begin("a", graph(), 200L, true))
        cache.complete(retry, false)
        cache.complete(one, true)
        val again = checkNotNull(cache.begin("a", graph(), 300L, true))
        cache.complete(again, true)
        assertNull(cache.begin("a", graph(), 400L, true))
        val explicit = checkNotNull(cache.begin("a", graph(), 500L, false))
        cache.complete(explicit, true)
        assertNotNull(cache.begin("b", graph(), 600L, true))
        cache.reset()
        cache.complete(explicit, true)
        assertNotNull(cache.begin("a", graph(), 700L, true))
    }

    @Test fun correctionsToTheSameTimestampAndTheNextMinuteAlwaysPass() {
        val first = checkNotNull(cache.begin("a", graph(), 0L, true))
        cache.complete(first, true)
        repeat(44) { assertNull(cache.begin("a", graph(), (it+1)*1_000L, true)) }
        val again = checkNotNull(cache.begin("a", graph(), 45_000L, true))
        cache.complete(again, true)
        for (next in listOf(bg.copy(sgv=123.0), bg.copy(delta="up"), bg.copy(high=160.0), bg)) {
            assertEquals(bg,next)
            val change = checkNotNull(cache.begin("a", graph(next), 46_000L, true))
            cache.complete(change,true)
        }
    }

    @Test fun aMinuteCgmTracePreservesEveryDistinctPoint() {
        val frames = mutableListOf<String>()
        repeat(60) { index ->
            val json = graph(bg.copy(timeStamp = bg.timeStamp + index * 60_000))
            for (offset in listOf(0L, 10_000L, 18_000L)) {
                val packet = cache.begin("a", json, index * 60_000L + offset, true) ?: continue
                frames.add(packet.body)
                cache.complete(packet, true)
            }
        }
        assertEquals(60,frames.size)
        assertEquals(60,frames.distinct().size)
    }
}
