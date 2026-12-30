package app.aaps.plugins.source

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class LumiHistoryBufferTest {
    @TempDir lateinit var dir: File
    private val t = 1_800_000_000_000L

    @Test fun queuedHistorySurvivesProcessRestartAndRetries() {
        val history = LumiHistoryBuffer(dir)
        repeat(2) { assertThat(history.offer(t-60_000,120.0,t,t+1000)).isTrue() }
        val fresh = LumiHistoryBuffer(dir)
        assertThat(fresh.before(t-60_000,t)).isEmpty()
        val first = fresh.before(t,t+1000)
        assertThat(first.single().time).isEqualTo(t-60_000)
        assertThat(fresh.before(t+60_000,t+61_000)).isEqualTo(first)
        fresh.acknowledge(first,t+61_000)
        assertThat(LumiHistoryBuffer(dir).before(t+60_000,t+61_000)).isEmpty()
    }

    @Test fun laterHeaderConflictFutureOrStaleCannotReleaseARepair() {
        val queue = LumiHistoryBuffer(dir)
        assertThat(queue.offer(t-120_000,119.0,t,t+1000)).isTrue()
        assertThat(queue.before(t-60_000,t)).isEmpty()
        assertThat(queue.before(t,t+90_000)).isEmpty()
        assertThat(queue.offer(t-120_000,118.0,t,t+1000)).isFalse()
        assertThat(queue.before(t,t+1000)).isEmpty()
        assertThat(queue.offer(t,120.0,t+60_000,t)).isFalse()
        assertThat(queue.offer(t-61_000,120.0,t,t)).isFalse()
        assertThat(queue.offer(t-30_000,Double.NaN,t,t)).isFalse()
    }

    @Test fun liveBeforeHistoryCanReleaseAtTheNextMinuteOnly() {
        val queue = LumiHistoryBuffer(dir)
        assertThat(queue.before(t,t+12_000)).isEmpty()
        for (i in 1..60) assertThat(queue.offer(t-i*60_000L,120.0,t,t+12_100)).isTrue()
        val restored = queue.before(t+60_000,t+72_000)
        assertThat(restored).hasSize(60)
        assertThat(restored.map { it.time }).isInStrictOrder()
        assertThat(restored.all { it.time < t }).isTrue()
    }

    @Test fun truncatedScratchDataCannotBlockSubsequentBatches() {
        val queue = LumiHistoryBuffer(dir)
        queue.offer(t-60_000,120.0,t,t+1000)
        dir.listFiles()!!.single().writeBytes(byteArrayOf(11, 0))
        assertThat(queue.before(t,t+1000)).isEmpty()
        assertThat(queue.offer(t-120_000,120.0,t,t+1000)).isTrue()
        assertThat(queue.before(t,t+1000).single().time).isEqualTo(t-120_000)
    }
}
