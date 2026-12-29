package app.aaps.implementation.maintenance

import androidx.documentfile.provider.DocumentFile
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.maintenance.CloudStorageProvider
import app.aaps.core.interfaces.maintenance.ExportResult
import app.aaps.core.interfaces.maintenance.FileListProvider
import app.aaps.core.interfaces.protection.ExportPasswordDataStore
import app.aaps.core.interfaces.sharedPreferences.KeyValueStore
import app.aaps.core.interfaces.storage.Storage
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.userEntry.UserEntryPresentationHelper
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.objects.crypto.CryptoUtil
import app.aaps.core.utils.receivers.DataInbox
import app.aaps.implementation.maintenance.cloud.CloudConstants
import app.aaps.implementation.maintenance.cloud.CloudStorageManager
import app.aaps.implementation.maintenance.formats.EncryptedPrefsFormat
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * The manual settings export to a local file: the file is created only when the user confirms.
 *
 * `prepareExport` runs before the confirmation and password dialogs. It used to create the file, so a
 * cancelled export left an empty file with a normal backup name in the preferences folder (#5802).
 *
 * Also the unattended export, which must wait for the cloud upload before it reports (#5796).
 */
class ImportExportPrefsImplExportTest : TestBaseWithProfile() {

    @Mock lateinit var sp: KeyValueStore
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var exportPasswordDataStore: ExportPasswordDataStore
    @Mock lateinit var encryptedPrefsFormat: EncryptedPrefsFormat
    @Mock lateinit var prefFileList: FileListProvider
    @Mock lateinit var uiInteraction: UiInteraction
    @Mock lateinit var dataInbox: DataInbox
    @Mock lateinit var cloudStorageManager: CloudStorageManager
    @Mock lateinit var userEntryPresentationHelper: UserEntryPresentationHelper
    @Mock lateinit var storage: Storage
    @Mock lateinit var cryptoUtil: CryptoUtil
    @Mock lateinit var applier: PreferenceImportApplier

    private lateinit var sut: ImportExportPrefsImpl

    @BeforeEach
    fun setUp() {
        sut = ImportExportPrefsImpl(
            aapsLogger, rh, sp, preferences, config, persistenceLayer, rxBus, exportPasswordDataStore, encryptedPrefsFormat,
            prefFileList, dateUtil, uiInteraction, context, dataInbox, activePlugin, cloudStorageManager,
            userEntryPresentationHelper, storage, cryptoUtil, applier
        )
        whenever(rh.gs(any<Int>())).thenReturn("msg")
        whenever(preferences.get(app.aaps.core.keys.StringKey.GeneralInstanceName)).thenReturn("test")
        whenever(dateUtil.toISOString(any())).thenReturn("2026-12-20T10:33:51Z")
        whenever(config.VERSION_NAME).thenReturn("test")
        whenever(config.FLAVOR).thenReturn("full")
        whenever(config.currentDeviceModelString).thenReturn("test")
        // Local only, and no stored password, so the dialogs would show.
        whenever(preferences.get(BooleanNonKey.ExportSettingsLocalEnabled)).thenReturn(true)
        whenever(preferences.get(BooleanNonKey.ExportSettingsCloudEnabled)).thenReturn(false)
        whenever(exportPasswordDataStore.getPasswordFromDataStore()).thenReturn(Triple("", false, false))
        whenever(prefFileList.ensurePreferenceDirExists()).thenReturn(mock<DocumentFile>())
        whenever(prefFileList.newPreferenceFileName()).thenReturn(FIRST_NAME, SECOND_NAME)
        whenever(prefFileList.newPreferenceFile(any())).thenReturn(mock<DocumentFile>())
    }

    @Test fun noWorkerOrPayloadForDisabledApsExport() {
        whenever(config.isEngineeringMode()).thenReturn(false)
        sut.exportApsResult("SMB", "{}", null)
        org.mockito.kotlin.verifyNoInteractions(dataInbox)
        whenever(config.isEngineeringMode()).thenReturn(true)
        sut.exportApsResult("SMB", "{}", null)
        verify(dataInbox).putAndEnqueue(ApsExportInbox, ImportExportPrefsImpl.ApsResultExportWorker.ApsResultData("SMB", "{}", null))
    }

    @Test
    fun preparingTheExport_createsNoFile() {
        val preparation = sut.prepareExport()

        assertThat(preparation?.fileName).isEqualTo(FIRST_NAME)
        verify(prefFileList, never()).newPreferenceFile(any())
    }

    @Test
    fun confirmingTheExport_createsTheFileTheDialogNamed() = runTest {
        sut.prepareExport()

        val outcome = sut.executeExport(PASSWORD)

        assertThat(outcome.localSuccess).isTrue()
        verify(prefFileList).newPreferenceFile(FIRST_NAME)
        verify(encryptedPrefsFormat).savePreferences(any(), any(), org.mockito.kotlin.eq(PASSWORD))
    }

    @Test
    fun aCancelledExportThenANewOne_createsOnlyTheNewFile() = runTest {
        // The user cancels the first dialog: nothing calls executeExport for it.
        sut.prepareExport()
        sut.prepareExport()

        val outcome = sut.executeExport(PASSWORD)

        assertThat(outcome.localSuccess).isTrue()
        verify(encryptedPrefsFormat).savePreferences(any(), any(), org.mockito.kotlin.eq(PASSWORD))
        verify(prefFileList, never()).newPreferenceFile(FIRST_NAME)
        verify(prefFileList).newPreferenceFile(SECOND_NAME)
    }

    @Test
    fun aFolderThatCannotBeOpened_stopsTheExportBeforeTheDialogs() {
        whenever(prefFileList.ensurePreferenceDirExists()).thenReturn(null)

        assertThat(sut.prepareExport()).isNull()
    }

    @Test
    fun aFileThatCannotBeCreated_isAFailedLocalExport() = runTest {
        whenever(prefFileList.newPreferenceFile(any())).thenReturn(null)
        sut.prepareExport()

        val result = sut.executeExport(PASSWORD)

        assertThat(result.localSuccess).isFalse()
    }

    // ----- The unattended export (#5796) -----

    /** It used to start the upload in the background and report success before the upload ran. */
    @Test
    fun unattendedCloudExport_waitsForTheUpload_andReportsItsFailure() = runTest {
        val provider = cloudOnly()
        whenever(provider.testConnection()).thenReturn(false)

        val result = sut.exportSharedPreferencesNonInteractive(PASSWORD)

        assertThat(result).isEqualTo(ExportResult(localSuccess = null, cloudSuccess = false))
    }

    @Test
    fun unattendedCloudExport_thatDoesNotAnswer_isAFailedUploadAtTheLimit() = runTest {
        val provider = cloudOnly()
        whenever(provider.testConnection()).doSuspendableAnswer { awaitCancellation() }

        val result = sut.exportSharedPreferencesNonInteractive(PASSWORD)

        assertThat(result).isEqualTo(ExportResult(localSuccess = null, cloudSuccess = false))
        assertThat(testScheduler.currentTime).isEqualTo(CloudConstants.UNATTENDED_UPLOAD_LIMIT.inWholeMilliseconds)
    }

    /** The cloud is chosen but not signed in, and the local export is off: nothing ran. */
    @Test
    fun unattendedExport_withNoPlaceThatCanRun_reportsNoResult() = runTest {
        cloudOnly()
        whenever(cloudStorageManager.isCloudStorageActive()).thenReturn(false)

        val result = sut.exportSharedPreferencesNonInteractive(PASSWORD)

        assertThat(result).isEqualTo(ExportResult(localSuccess = null, cloudSuccess = null))
    }

    @Test fun missingSettingsFolderCannotActivateExports() = runTest {
        val provider = mock<CloudStorageProvider>()
        whenever(cloudStorageManager.getProvider(any())).thenReturn(provider)
        val manager = app.aaps.implementation.maintenance.cloud.CloudDirectoryManagerImpl(
            mock(), mock(), preferences, cloudStorageManager)
        whenever(provider.getOrCreateFolderPath(any())).thenReturn(null)
        assertThat(manager.setupCloudStorage()).isFalse()
        verify(cloudStorageManager, never()).setActiveStorageType(any())
        verify(provider, never()).setSelectedFolderId(any())
        whenever(provider.getOrCreateFolderPath(any())).thenReturn("settings")
        assertThat(manager.setupCloudStorage()).isTrue()
        verify(provider).setSelectedFolderId("settings")
        verify(cloudStorageManager).setActiveStorageType(any())
    }

    private fun cloudOnly(): CloudStorageProvider {
        val provider = mock<CloudStorageProvider>()
        whenever(preferences.get(BooleanNonKey.ExportSettingsLocalEnabled)).thenReturn(false)
        whenever(preferences.get(BooleanNonKey.ExportSettingsCloudEnabled)).thenReturn(true)
        whenever(cloudStorageManager.isCloudStorageActive()).thenReturn(true)
        whenever(cloudStorageManager.getActiveProvider()).thenReturn(provider)
        return provider
    }

    private companion object {

        const val FIRST_NAME = "2026-12-20_103351_full.json"
        const val SECOND_NAME = "2026-12-20_103412_full.json"
        const val PASSWORD = "password"
    }
}
