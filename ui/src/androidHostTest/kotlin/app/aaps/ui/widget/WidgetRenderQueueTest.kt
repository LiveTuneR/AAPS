package app.aaps.ui.widget

import kotlinx.coroutines.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WidgetRenderQueueTest {
    @Test fun burstDuringRenderRetainsExactlyOneFreshFollowUp() = runBlocking {
        withTimeout(3_000) {
            val queue = WidgetRenderQueue()
            val reasons = mutableListOf<String>()
            val redraw = CompletableDeferred<Unit>()
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                queue.renderEach {
                    reasons += it
                    if (it == "first") repeat(100) { i -> queue.request("new $i") }
                    else redraw.complete(Unit)
                }
            }
            queue.request("first")
            redraw.await()
            collector.cancelAndJoin()
            assertEquals(listOf("first", "new 99"), reasons)
        }
    }
}
