package app.aaps.pump.apex.connectivity.bluetooth

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ApexFrameDispatchTest {
    @Test fun queuedReadingsOwnIndependentCopiesOfTheAndroidBuffer() = runTest {
        val buffer = byteArrayOf(1, 2)
        val seen = mutableListOf<List<Byte>>()
        dispatchApexFrame(buffer) { seen.add(it.toList()) }
        buffer[0] = 3
        dispatchApexFrame(buffer) { seen.add(it.toList()) }
        buffer.fill(0)
        assertThat(seen).isEmpty()
        runCurrent()
        assertThat(seen).containsExactly(listOf<Byte>(1,2),listOf<Byte>(3,2)).inOrder()
    }

    @Test fun noFrameIsInventedForMissingOrEmptyData() = runTest {
        dispatchApexFrame(null) { error("unexpected frame") }
        dispatchApexFrame(byteArrayOf()) { error("unexpected frame") }
        runCurrent()
    }
}
