package app.aaps.plugins.sync.nsclientV3

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.net.UnknownHostException
import java.nio.channels.UnresolvedAddressException
import kotlin.test.assertFailsWith

@OptIn(ExperimentalCoroutinesApi::class)
class NsUploadPauseTest {
    @Test fun onlyNameResolutionBacksOffAndABurstGetsOneFollowUp() = runTest {
        val pause = NsUploadPause(testScheduler.timeSource)
        var calls = 0
        pause.onFailure(IllegalStateException("unknown host text in server response"))
        assertThat(pause.blocked()).isFalse()
        assertThat(pause.defer(this) { calls++ }).isFalse()
        pause.onFailure(IllegalStateException(UnknownHostException()))
        assertThat(pause.blocked()).isTrue()
        repeat(100) { assertThat(pause.defer(this) { calls++ }).isTrue() }
        testScheduler.advanceTimeBy(14_999)
        assertThat(calls).isEqualTo(0)
        testScheduler.advanceUntilIdle()
        assertThat(testScheduler.currentTime).isEqualTo(15_000)
        assertThat(calls).isEqualTo(1)
        assertThat(pause.blocked()).isFalse()
    }

    @Test fun reconnectAndNewFailureCannotBeOverriddenByOldWakeUp() = runTest {
        val pause = NsUploadPause(testScheduler.timeSource)
        var calls = 0
        pause.onFailure(UnresolvedAddressException())
        assertThat(pause.defer(this) { calls++ }).isTrue()
        testScheduler.advanceTimeBy(5_000)
        pause.clear()
        assertThat(pause.blocked()).isFalse()
        pause.onFailure(UnknownHostException())
        testScheduler.advanceUntilIdle()
        assertThat(calls).isEqualTo(0)
        assertThat(pause.blocked()).isTrue()
        testScheduler.advanceTimeBy(5_000)
        assertThat(pause.blocked()).isFalse()
    }

    @Test fun emptyOrSensitiveFailuresOnlyReportStageAndType() {
        for (detail in listOf(null, "   ", "https://example.invalid/path?token=sample", "Authorization: Bearer sample", "{payload}")) {
            assertThat(IllegalStateException(detail).nsFailureText("Bg")).isEqualTo("Bg (IllegalStateException)")
        }
        assertThat(IllegalStateException("Network error").nsFailureText("Bg")).isEqualTo("Network error")
        assertFailsWith<CancellationException> { CancellationException("stop").nsFailureText("Bg") }
    }
}
