package app.aaps.implementation.maintenance

import app.aaps.core.interfaces.logging.LoggerUtils
import app.aaps.core.interfaces.maintenance.FileListProvider
import app.aaps.core.interfaces.sync.NsClient
import app.aaps.implementation.maintenance.cloud.CloudStorageManager
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.whenever

class MaintenanceImplTest : TestBaseWithProfile() {

    @Mock lateinit var nsClient: NsClient
    @Mock lateinit var loggerUtils: LoggerUtils
    @Mock lateinit var fileListProvider: FileListProvider
    @Mock lateinit var cloudStorageManager: CloudStorageManager

    private lateinit var sut: MaintenanceImpl

    @BeforeEach
    fun mock() {
        sut = MaintenanceImpl(context, rh, preferences, nsClient, aapsLogger, config, fileListProvider, loggerUtils, cloudStorageManager)
        whenever(loggerUtils.logDirectory).thenReturn("src/androidHostTest/assets/logger")
    }

    @Test fun logFilesTest() {
        var logs = sut.getLogFiles(2)
        assertThat(logs.map { it.name }).containsExactly(
            "AndroidAPS.log",
            "AndroidAPS.2018-01-03_01-01-00.1.zip",
        ).inOrder()
        logs = sut.getLogFiles(10)
        assertThat(logs).hasSize(4)
    }

    @Test fun numericRotationAndTempFiles(@org.junit.jupiter.api.io.TempDir dir: java.io.File) {
        whenever(loggerUtils.logDirectory).thenReturn(dir.path)
        val active = java.io.File(dir, "AndroidAPS.log").also { it.writeText("open") }
        val archives = (1..11).map { java.io.File(dir, "AndroidAPS._2026-10-02_01-01-00_.$it.zip").also { f -> f.writeText("x") } }
        val other = java.io.File(dir, "AndroidAPS_LOG_1234567890000.log.zip").also { it.writeText("other") }
        assertThat(sut.getLogFiles(4)).containsExactly(active, archives[10], archives[9], archives[8]).inOrder()
        val folder = org.mockito.kotlin.mock<androidx.documentfile.provider.DocumentFile>()
        whenever(fileListProvider.ensureTempDirExists()).thenReturn(folder)
        fun document(name: String, time: Long) = org.mockito.kotlin.mock<androidx.documentfile.provider.DocumentFile>().also {
            whenever(it.name).thenReturn(name)
            whenever(it.isFile).thenReturn(true)
            whenever(it.lastModified()).thenReturn(time)
        }
        val expired = document(other.name, 1)
        val recent = document(other.name, System.currentTimeMillis())
        val unknown = document(other.name, 0)
        val unrelated = document("settings.zip", 1)
        whenever(folder.listFiles()).thenReturn(arrayOf(expired, recent, unknown, unrelated))
        sut.deleteLogs(3)
        assertThat(sut.getLogFiles(20)).containsExactly(active, archives[10], archives[9]).inOrder()
        assertThat(other.exists()).isTrue()
        org.mockito.kotlin.verify(expired).delete()
        for (f in listOf(recent, unknown, unrelated)) org.mockito.kotlin.verify(f,org.mockito.kotlin.never()).delete()
    }

    @Test fun zipClosesAndPropagatesWriteFailure(@org.junit.jupiter.api.io.TempDir dir: java.io.File) {
        val input = java.io.File(dir,"AndroidAPS.log").also { it.writeText("example") }
        val bytes = java.io.ByteArrayOutputStream()
        sut.writeLogArchive(bytes, listOf(input))
        java.util.zip.ZipInputStream(bytes.toByteArray().inputStream()).use {
            assertThat(it.nextEntry.name).isEqualTo(input.name)
            assertThat(it.readBytes().decodeToString()).isEqualTo("example")
        }
        var closed = false
        val failure = object : java.io.OutputStream() {
            override fun write(b: Int) { throw java.io.IOException("storage full") }
            override fun close() { closed = true }
        }
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException::class.java) {
            sut.writeLogArchive(failure, listOf(input))
        }
        assertThat(closed).isTrue()
    }
}
