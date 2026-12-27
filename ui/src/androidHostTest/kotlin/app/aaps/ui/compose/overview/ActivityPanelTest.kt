package app.aaps.ui.compose.overview

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class ActivityPanelTest {
    private val t = 1_800_000_000_000L
    private val min = 60_000L
    private val sample = ActivitySummary(t - 20 * min, t - 10 * min, t, t, 100L, 77.0)

    @Test
    fun unavailableOrRevokedAccessNeverRendersMetrics() {
        for (access in ActivityAccess.entries.filterNot { it == ActivityAccess.AVAILABLE }) {
            assertNull(ActivitySnapshot(access, sample).visibleAt(t))
        }
        assertNull(ActivitySnapshot(ActivityAccess.AVAILABLE, null).visibleAt(t))
        assertEquals(sample, ActivitySnapshot(ActivityAccess.AVAILABLE, sample).visibleAt(t))
    }

    @Test
    fun expireAtEarliestBoundAndHideFutureOrInvalidTimes() {
        val current = ActivitySnapshot(ActivityAccess.AVAILABLE, sample)
        assertNull(current.visibleAt(t - 1))
        assertNull(current.visibleAt(t + 15 * min))
        assertEquals(sample, current.visibleAt(t + 15 * min - 1))
        val older = sample.copy(startMs = t - 150 * min, endMs = t - 119 * min)
        assertTrue(older.validAt(t))
        assertNull(ActivitySnapshot(ActivityAccess.AVAILABLE, older).visibleAt(t + min))
        assertNull(ActivitySnapshot(ActivityAccess.AVAILABLE, sample.copy(endMs = t + min)).visibleAt(t))
        assertNull(ActivitySnapshot(ActivityAccess.AVAILABLE, sample.copy(startMs = t)).visibleAt(t))
    }

    @Test
    fun legacyCacheOnlyMatchesExactOriginIdentityAndStart() {
        val start = t - 20 * min
        val received = t - min
        val json = """[{"id":"a","sourcePackage":"test","start":$start,"received":$received,"steps":123,"hr":76}]"""
        assertEquals(received, firstReceipt(json, "a", "test", start, t))
        assertEquals(t, firstReceipt(json, "a", "other", start, t))
        assertEquals(t, firstReceipt(json, "b", "test", start, t))
        assertEquals(t, firstReceipt(json, "a", "test", start + min, t))
        assertEquals(t, firstReceipt("", "a", "test", start, t))
        assertEquals(t, firstReceipt(null, "a", "test", start, t))
        assertEquals(t, firstReceipt("A".repeat(512001), "a", "test", start, t))
    }
}
