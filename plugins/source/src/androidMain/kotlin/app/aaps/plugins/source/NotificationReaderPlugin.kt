package app.aaps.plugins.source

import android.content.Context
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PermissionGroup
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcPluginByoda
import app.aaps.plugins.source.compose.BgSourceComposeContent
import app.aaps.plugins.source.notificationreader.PackageConfig
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL

@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(530)
@SingleIn(AppScope::class)
@Inject
class NotificationReaderPlugin(
    rh: ResourceHelper,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    config: Config,
    private val context: Context,
    notificationManager: NotificationManager,
) : AbstractBgSourcePlugin(
    pluginDescription = PluginDescription()
        .mainType(PluginType.BGSOURCE)
        .composeContent { _ ->
            BgSourceComposeContent(
                title = rh.gs(R.string.notification_reader)
            )
        }
        .icon(IcPluginByoda)
        .pluginName(TextRef.AndroidRes(R.string.notification_reader))
        .preferencesVisibleInSimpleMode(false)
        .description(TextRef.AndroidRes(R.string.description_source_notification_reader)),
    ownPreferences = emptyList(),
    aapsLogger, rh, preferences, config, notificationManager
), BgSource {

    // Enumerating plugins at startup must not open the assets or rewrite settings.
    private val bundledConfig by lazy { loadPackageConfig() }
    @Volatile private var updatedConfig: PackageConfig? = null
    val packageConfig: PackageConfig get() = updatedConfig ?: bundledConfig
    private var updateJob: Job? = null
    @Volatile private var lastCheckedAt: Long? = null

    override suspend fun onStart() {
        super.onStart()
        if (updateJob?.isActive == true) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastCheckedAt?.let { now - it in 0L until 3_600_000L } == true) return
        updateJob = CoroutineScope(Dispatchers.IO).launch {
            packageConfig // Warm up the bundled definitions off the notification callback.
            if (updateDefinitionsFromRemote(::readDefinitions)) lastCheckedAt = android.os.SystemClock.elapsedRealtime()
        }
    }

    override suspend fun onStop() {
        updateJob?.cancel()
        updateJob = null
        super.onStop()
    }

    override fun requiredPermissions(): List<PermissionGroup> = listOf(
        PermissionGroup(
            permissions = listOf(PERMISSION_NOTIFICATION_LISTENER),
            rationaleTitle = TextRef.AndroidRes(R.string.permission_notification_listener_title),
            rationaleDescription = TextRef.AndroidRes(R.string.permission_notification_listener_description),
            special = true,
        )
    )

    private fun loadPackageConfig(): PackageConfig {
        val stored = try {
            preferences.get(StringNonKey.NotificationReaderPackages).takeIf { it.isNotBlank() }?.let(PackageConfig::fromJson)
        } catch (_: Exception) {
            aapsLogger.warn(LTag.BGSOURCE, "Unreadable notification reader cache")
            null
        }
        val asset: String
        val bundled = try {
            asset = context.assets.open(PACKAGE_CONFIG_ASSET).bufferedReader().use { it.readText() }
            PackageConfig.fromJson(asset)
        } catch (_: Exception) {
            return stored ?: PackageConfig(0, emptySet(), emptyMap(), emptyMap())
        }
        if (stored != null && stored.version >= bundled.version) return stored
        try {
            preferences.put(StringNonKey.NotificationReaderPackages, asset)
        } catch (_: Exception) {
            aapsLogger.warn(LTag.BGSOURCE, "Cannot cache notification reader definitions")
        }
        return bundled
    }

    private suspend fun readDefinitions(): String {
        val connection = URL(REMOTE_DEFINITIONS_URL).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.instanceFollowRedirects = false
            check(connection.responseCode == HttpURLConnection.HTTP_OK)
            connection.inputStream.bufferedReader().use { reader ->
                val data = StringBuilder()
                val chunk = CharArray(4096)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = reader.read(chunk)
                    if (count < 0) break
                    check(data.length + count <= MAX_DEFINITION_CHARS)
                    data.append(chunk, 0, count)
                }
                data.toString()
            }
        } finally {
            connection.disconnect()
        }
    }

    internal suspend fun updateDefinitionsFromRemote(fetch: suspend () -> String): Boolean {
        try {
            val remoteJson = fetch()
            currentCoroutineContext().ensureActive()
            if (remoteJson.length > MAX_DEFINITION_CHARS) return false
            val remoteConfig = PackageConfig.fromJson(remoteJson)
            currentCoroutineContext().ensureActive()
            if (remoteConfig.version > packageConfig.version) {
                aapsLogger.info(LTag.BGSOURCE, "Updating notification reader definitions: v${packageConfig.version} → v${remoteConfig.version}")
                preferences.put(StringNonKey.NotificationReaderPackages, remoteJson)
                updatedConfig = remoteConfig
            } else {
                aapsLogger.debug(LTag.BGSOURCE, "Notification reader definitions up to date (v${packageConfig.version})")
            }
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            aapsLogger.debug(LTag.BGSOURCE, "Failed to fetch remote definitions: ${e.javaClass.simpleName}")
            return false
        }
    }

    companion object {

        const val PERMISSION_NOTIFICATION_LISTENER = "app.aaps.permission.NOTIFICATION_LISTENER"
        private const val PACKAGE_CONFIG_ASSET = "notification_reader_packages.json"
        private const val MAX_DEFINITION_CHARS = 256 * 1024
        private const val REMOTE_DEFINITIONS_URL = "https://raw.githubusercontent.com/nightscout/AndroidAPS/refs/heads/versions/notification_reader_packages.json"
    }
}
