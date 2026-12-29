package app.aaps.implementation.maintenance

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LoggerUtils
import app.aaps.core.interfaces.maintenance.ExportResult
import app.aaps.core.interfaces.maintenance.FileListProvider
import app.aaps.core.interfaces.maintenance.Maintenance
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.sync.NsClient
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.CoreUiStrings
import app.aaps.implementation.maintenance.cloud.CloudConstants
import app.aaps.implementation.maintenance.cloud.CloudStorageManager
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class MaintenanceImpl(
    private val context: Context,
    private val rh: ResourceHelper,
    private val preferences: Preferences,
    private val nsClient: NsClient,
    private val aapsLogger: AAPSLogger,
    private val config: Config,
    private val fileListProvider: FileListProvider,
    private val loggerUtils: LoggerUtils,
    private val cloudStorageManager: CloudStorageManager
) : Maintenance {

    override suspend fun executeSendLogs(): ExportResult {
        val amount = preferences.get(IntKey.MaintenanceLogsAmount)
        val logs = getLogFiles(amount)
        if (logs.isEmpty()) return ExportResult(localSuccess = false)
        val zip = fileListProvider.ensureTempDirExists()?.createFile("application/zip", constructName())
            ?: return ExportResult(localSuccess = false)
        try {
            // The stream owns its descriptor until the central directory has been closed.
            val output = context.contentResolver.openOutputStream(zip.uri, "w")
                ?: throw IOException("Log archive has no writable stream")
            writeLogArchive(output, logs)
        } catch (error: Exception) {
            runCatching { zip.delete() } // only the incomplete document just created
            if (error is CancellationException) throw error
            aapsLogger.error("Cannot write log archive", error)
            return ExportResult(localSuccess = false)
        }

        val logEmail = preferences.get(BooleanNonKey.ExportLogEmailEnabled)
        val logCloud = preferences.get(BooleanNonKey.ExportLogCloudEnabled)
        val isCloudActive = cloudStorageManager.isCloudStorageActive()
        val cloudEnabled = logCloud && isCloudActive

        var emailSuccess: Boolean? = null
        var cloudSuccess: Boolean? = null

        if (logEmail || !cloudEnabled) {
            emailSuccess = try {
                val recipient = preferences.get(StringKey.MaintenanceEmail)
                val emailIntent = sendMail(zip.uri, recipient, "Log Export")
                context.startActivity(emailIntent)
                true
            } catch (e: Exception) {
                aapsLogger.error("Failed to launch email intent", e)
                false
            }
        }

        if (cloudEnabled) {
            cloudSuccess = performCloudLogUpload(zip)
        }

        return ExportResult(localSuccess = emailSuccess, cloudSuccess = cloudSuccess)
    }

    override fun deleteLogs(keep: Int) {
        val logDir = File(loggerUtils.logDirectory)
        if (keep < 1) return
        val archives = logDir.listFiles()?.filter { it.isFile && it.name.endsWith(".zip") } ?: return
        for (prefix in listOf("AndroidAPS.", "autotune.")) {
            // The active log is the first of the retained files.
            archives.filter { it.name.startsWith(prefix) }.sortedWith(logOrder)
                .drop(keep - 1).forEach { it.delete() }
        }
        // Exports share this directory with other features. Preserve active, unrelated and undated files.
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60_000L
        fileListProvider.ensureTempDirExists()?.listFiles()?.forEach { document ->
            val name = document.name ?: return@forEach
            if (exportName.matches(name) && document.isFile && document.lastModified() in 1 until cutoff)
                document.delete()
        }
    }

    private val exportName = Regex("""AndroidAPS_LOG_[0-9]{13}[.]log(?:[.]zip)?""")
    private val logOrder = compareByDescending<File> { it.name.endsWith(".log") }
        .thenByDescending { it.name.substringBeforeLast(".zip").substringBeforeLast('.') }
        .thenByDescending { it.name.removeSuffix(".zip").substringAfterLast('.').toLongOrNull() ?: -1L }
        .thenByDescending { it.name }

    private suspend fun performCloudLogUpload(zipFile: DocumentFile): Boolean {
        return try {
            val provider = cloudStorageManager.getActiveProvider() ?: return false
            val bytes = context.contentResolver.openInputStream(zipFile.uri)?.use { it.readBytes() } ?: return false
            !provider.uploadFileToPath(zipFile.name ?: "logs.zip", bytes, "application/zip", CloudConstants.CLOUD_PATH_LOGS).isNullOrBlank()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            aapsLogger.error("Cloud log upload failed", e)
            false
        }
    }

    internal fun getLogFiles(amount: Int): List<File> =
        File(loggerUtils.logDirectory).listFiles().orEmpty()
            .filter { it.isFile && (it.name == "AndroidAPS.log" ||
                it.name.startsWith("AndroidAPS.") && it.name.endsWith(".zip") && !it.name.endsWith(".log.zip")) }
            .sortedWith(logOrder)
            .take(amount.coerceAtLeast(0))

    private fun constructName(): String = "AndroidAPS_LOG_" + System.currentTimeMillis() + ".log.zip"

    internal fun writeLogArchive(output: OutputStream, files: List<File>) {
        ZipOutputStream(BufferedOutputStream(output)).use { zip ->
            for (file in files) {
                zip.putNextEntry(ZipEntry(file.name))
                file.inputStream().use { input -> input.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    @Suppress("SameParameterValue")
    private fun sendMail(attachmentUri: Uri, recipient: String, subject: String): Intent {
        val builder = StringBuilder()
        builder.append("ADD TIME OF EVENT HERE: " + System.lineSeparator())
        builder.append("ADD ISSUE DESCRIPTION OR GITHUB ISSUE REFERENCE NUMBER: " + System.lineSeparator())
        builder.append("-------------------------------------------------------" + System.lineSeparator())
        builder.append("(Please remember this will send only very recent logs." + System.lineSeparator())
        builder.append("If you want to provide logs for event older than a few hours," + System.lineSeparator())
        builder.append("you have to do it manually)" + System.lineSeparator())
        builder.append("-------------------------------------------------------" + System.lineSeparator())
        builder.append(rh.gs(config.appName) + " " + config.VERSION + System.lineSeparator())
        if (config.AAPSCLIENT) builder.append("NSCLIENT" + System.lineSeparator())
        builder.append("Build: " + config.BUILD_VERSION + System.lineSeparator())
        builder.append("Remote: " + config.REMOTE + System.lineSeparator())
        builder.append("Flavor: " + config.FLAVOR + config.BUILD_TYPE + System.lineSeparator())
        builder.append(rh.gs(CoreUiStrings.value_with_unit, rh.gs(CoreUiStrings.configbuilder_nightscoutversion_label), nsClient.detectedNsVersion() ?: "UNKNOWN") + System.lineSeparator())
        if (config.isEngineeringMode()) builder.append(rh.gs(CoreUiStrings.engineering_mode_enabled))
        val body = builder.toString()
        aapsLogger.debug("sending email to $recipient with subject $subject")
        val emailIntent = Intent(Intent.ACTION_SEND)
        emailIntent.type = "text/plain"
        emailIntent.putExtra(Intent.EXTRA_EMAIL, arrayOf(recipient))
        emailIntent.putExtra(Intent.EXTRA_SUBJECT, subject)
        emailIntent.putExtra(Intent.EXTRA_TEXT, body)
        emailIntent.putExtra(Intent.EXTRA_STREAM, attachmentUri)
        emailIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return emailIntent
    }
}
