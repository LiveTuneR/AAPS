package app.aaps.ui.compose.overview

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.changes.DeletionChange
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.response.ChangesResponse
import androidx.health.connect.client.response.ReadRecordsResponse
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.time.Instant

class SamsungActivityReaderTest {
    private val t = 1_798_000_000_000L
    private val client = mock<HealthConnectClient>()
    private val controller = mock<PermissionController>()
    private val reader = SamsungActivityReader()
    private val grants = setOf(HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND,
        HealthPermission.getReadPermission(StepsRecord::class))

    private suspend fun setUp() {
        val features = mock<HealthConnectFeatures>()
        whenever(client.features).thenReturn(features)
        whenever(features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND))
            .thenReturn(HealthConnectFeatures.FEATURE_STATUS_AVAILABLE)
        whenever(client.permissionController).thenReturn(controller)
        whenever(controller.getGrantedPermissions()).thenReturn(grants)
        whenever(client.getChangesToken(any())).thenReturn("baseline")
        val item = mock<StepsRecord>()
        val metadata = mock<Metadata>()
        whenever(metadata.id).thenReturn("sample")
        whenever(metadata.dataOrigin).thenReturn(DataOrigin("com.sec.android.app.shealth"))
        whenever(item.metadata).thenReturn(metadata)
        whenever(item.startTime).thenReturn(Instant.ofEpochMilli(t-90_000))
        whenever(item.endTime).thenReturn(Instant.ofEpochMilli(t-30_000))
        whenever(item.count).thenReturn(44L)
        val page = mock<ReadRecordsResponse<StepsRecord>>()
        whenever(page.records).thenReturn(listOf(item))
        whenever(client.readRecords(any<ReadRecordsRequest<StepsRecord>>())).thenReturn(page)
    }

    @Test fun noWorkoutNoHeartPermissionCursorAndDeletion() = runTest {
        setUp()
        assertEquals(44L,reader.read(client,t)?.steps)
        val same = mock<ChangesResponse>()
        whenever(same.nextChangesToken).thenReturn("next")
        whenever(client.getChanges("baseline")).thenReturn(same)
        assertNull(reader.read(client,t+300_000))
        val remove = mock<ChangesResponse>()
        val change = mock<DeletionChange>()
        whenever(change.recordId).thenReturn("sample")
        whenever(remove.changes).thenReturn(listOf(change))
        whenever(remove.nextChangesToken).thenReturn("removed")
        whenever(client.getChanges("next")).thenReturn(remove)
        assertEquals(ActivityWindow(null,null,null,null,false), reader.read(client,t+600_000))
        verify(client,times(1)).readRecords(any<ReadRecordsRequest<StepsRecord>>())
    }

    @Test fun cursorExpiryReseedsBoundedWindowAndAccessRevocationStopsRead() = runTest {
        setUp()
        assertEquals(44L,reader.read(client,t)?.steps)
        val expired = mock<ChangesResponse>()
        whenever(expired.changesTokenExpired).thenReturn(true)
        whenever(client.getChanges("baseline")).thenReturn(expired)
        assertEquals(44L,reader.read(client,t+300_000)?.steps)
        verify(client,times(2)).readRecords(any<ReadRecordsRequest<StepsRecord>>())
        whenever(controller.getGrantedPermissions()).thenReturn(emptySet())
        try {
            reader.read(client,t+600_000)
            fail<Unit>("Access was revoked")
        } catch (_: SecurityException) { }
        verify(client,times(1)).getChanges(any())
    }

    @Test fun noPublicationAfterAccessLostDuringPageRead() = runTest {
        setUp()
        whenever(controller.getGrantedPermissions()).thenReturn(grants, emptySet())
        try {
            reader.read(client,t)
            fail<Unit>("Result published after permission loss")
        } catch (_: SecurityException) { }
    }

    @Test fun longHeartRateRecordKeepsNewestValidSampleEvenAfter3600Others() = runTest {
        setUp()
        whenever(controller.getGrantedPermissions()).thenReturn(
            setOf(HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND, HealthPermission.getReadPermission(HeartRateRecord::class))
        )
        val item = mock<HeartRateRecord>()
        val metadata = mock<Metadata>()
        whenever(metadata.id).thenReturn("pulse")
        whenever(metadata.dataOrigin).thenReturn(DataOrigin("com.sec.android.app.shealth"))
        whenever(item.metadata).thenReturn(metadata)
        whenever(item.startTime).thenReturn(Instant.ofEpochMilli(t - 1_700_000))
        whenever(item.endTime).thenReturn(Instant.ofEpochMilli(t))
        val samples = List(3_601) { HeartRateRecord.Sample(Instant.ofEpochMilli(t - 1_600_000 + it * 400L), 72L) } +
            listOf(HeartRateRecord.Sample(Instant.ofEpochMilli(t - 1500), 81L), HeartRateRecord.Sample(Instant.ofEpochMilli(t + 1), 91L))
        whenever(item.samples).thenReturn(samples)
        val page = mock<ReadRecordsResponse<HeartRateRecord>>()
        whenever(page.records).thenReturn(listOf(item))
        whenever(client.readRecords(any<ReadRecordsRequest<HeartRateRecord>>())).thenReturn(page)
        assertEquals(ActivityWindow(null, null, 81L, t - 1500, false), reader.read(client, t))
    }

    @Test fun deltaBacklogReseedsAfterFourCallsAndRevocationDropsCursor() = runTest {
        setUp()
        assertEquals(44L, reader.read(client, t)?.steps)
        val busy = mock<ChangesResponse>()
        whenever(busy.hasMore).thenReturn(true)
        whenever(busy.nextChangesToken).thenReturn("next")
        whenever(client.getChanges(any())).thenReturn(busy)
        assertEquals(44L, reader.read(client, t + 60_000)?.steps)
        verify(client, times(4)).getChanges(any())
        whenever(controller.getGrantedPermissions()).thenReturn(emptySet(), grants, grants)
        try {
            reader.read(client, t + 120_000)
            fail<Unit>("Access was revoked")
        } catch (_: SecurityException) { }
        assertEquals(44L, reader.read(client, t + 180_000)?.steps)
        verify(client, times(4)).getChanges(any())
        verify(client, times(3)).getChangesToken(any())
    }

    @Test fun interruptedBaselineDoesNotDetachTheLastCommittedWindowFromItsCursor() = runTest {
        setUp()
        assertEquals(44L, reader.read(client, t)?.steps)
        val expired = mock<ChangesResponse>()
        whenever(expired.changesTokenExpired).thenReturn(true)
        val same = mock<ChangesResponse>()
        whenever(same.nextChangesToken).thenReturn("next")
        whenever(client.getChanges("baseline")).thenReturn(expired, same)
        whenever(client.getChangesToken(any())).thenThrow(kotlinx.coroutines.CancellationException())
        try {
            reader.read(client, t + 60_000)
            fail<Unit>("Cancellation swallowed")
        } catch (_: kotlinx.coroutines.CancellationException) { }
        assertNull(reader.read(client, t + 120_000))
        verify(client, times(2)).getChanges("baseline")
    }
}
