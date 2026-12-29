package app.aaps

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class StartupVacuumTest {
    @Test fun skipsLargeDatabasesWhenAndroidWouldLoseItsReserve() {
        val mb = 1024L * 1024L
        assertThat(startupVacuumFits(1600 * mb, 2048 * mb, 512 * mb, false)).isFalse()
        assertThat(startupVacuumFits(1536 * mb, 2048 * mb, 512 * mb, false)).isFalse()
        assertThat(startupVacuumFits(1600 * mb, 4096 * mb, 512 * mb, false)).isTrue()
        assertThat(startupVacuumFits(1, 4096 * mb, 512 * mb, true)).isFalse()
    }

    @Test fun inconclusiveStatisticsCannotAuthorizeAHeavyStartupOperation() {
        assertThat(startupVacuumFits(-1, Long.MAX_VALUE, 100, false)).isFalse()
        assertThat(startupVacuumFits(32, 0, 0, false)).isFalse()
        assertThat(startupVacuumFits(Long.MAX_VALUE, Long.MAX_VALUE, 20, false)).isFalse()
    }
}
