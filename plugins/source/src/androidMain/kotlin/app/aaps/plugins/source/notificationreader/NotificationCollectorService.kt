package app.aaps.plugins.source.notificationreader

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.di.MetroMemberInjector
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.source.NotificationReaderPlugin
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class NotificationCollectorService : NotificationListenerService() {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var notificationReaderPlugin: NotificationReaderPlugin
    @Inject lateinit var persistenceLayer: PersistenceLayer
    @Inject lateinit var profileFunction: ProfileFunction
    @Inject lateinit var preferences: Preferences

    private var parser: NotificationParser? = null
    private var parserConfig: PackageConfig? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // NotificationListenerService is its own framework base class, so this cannot use MetroService.
        // Calling the injector directly is what MetroService does anyway.
        (applicationContext as MetroMemberInjector).injectMembers(this)
        aapsLogger.debug(LTag.BGSOURCE, "NotificationCollectorService created")
    }

    private val deduplicator by lazy {
        GlucoseDeduplicator(
            packageConfig = notificationReaderPlugin.packageConfig,
            store = object : GlucoseDeduplicator.StateStore {
                override fun load(): String? =
                    preferences.get(StringNonKey.NotificationReaderDedupState).takeIf { it.isNotBlank() }

                override fun save(json: String) {
                    preferences.put(StringNonKey.NotificationReaderDedupState, json)
                }
            }
        )
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
        aapsLogger.debug(LTag.BGSOURCE, "NotificationCollectorService destroyed")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val packageName = sbn.packageName
        if (!notificationReaderPlugin.isEnabled()) return
        val config = notificationReaderPlugin.packageConfig
        if (!config.isSupportedPackage(packageName)) return
        if (parserConfig !== config) {
            parser = NotificationParser(config)
            parserConfig = config
        }

        aapsLogger.debug(LTag.BGSOURCE, "Notification from: $packageName")
        processNotification(sbn.notification, packageName)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) = Unit

    private fun processNotification(notification: Notification?, packageName: String) {
        if (notification == null) return

        val texts = extractTexts(notification)
        if (texts.isEmpty()) {
            aapsLogger.debug(LTag.BGSOURCE, "No text in notification from $packageName")
            return
        }

        val useMgdl = profileFunction.getUnits() == GlucoseUnit.MGDL
        val result = parser?.extractGlucose(texts, packageName, useMgdl) ?: return

        val now = System.currentTimeMillis()
        val config = parserConfig ?: return
        // Take the insertion lock in arrival order, then do database and preference I/O on IO.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                deduplicator.record(packageName, now, config) {
                    withContext(Dispatchers.IO) {
                        val value = result.glucoseMgdl.toDouble()
                        val gv = GV(
                            timestamp = now, value = value, raw = null, noise = null,
                            trendArrow = trendArrow(now, value), sourceSensor = result.sourceSensor
                        )
                        currentCoroutineContext().ensureActive()
                        if (!notificationReaderPlugin.isEnabled() || !notificationReaderPlugin.packageConfig.isSupportedPackage(packageName))
                            return@withContext false
                        persistenceLayer.insertCgmSourceData(Sources.NotificationReader, listOf(gv), emptyList(), null)
                        true
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                aapsLogger.error(LTag.BGSOURCE, "Error inserting glucose data", e)
            }
        }
    }

    /**
     * The arrow of the new reading, from the readings stored before it, see [TrendFromHistory]. The
     * reading matters more than its arrow, so a failed lookup gives no arrow instead of no reading.
     */
    private suspend fun trendArrow(timestamp: Long, valueMgdl: Double): TrendArrow =
        try {
            val history = persistenceLayer.getBgReadingsDataFromTimeToTime(timestamp - TrendFromHistory.maxAge, timestamp, false)
            TrendFromHistory.arrow(timestamp, valueMgdl, history)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.BGSOURCE, "Trend of the new reading could not be worked out", e)
            TrendArrow.NONE
        }

    /**
     * Extract visible text from notification.
     * Tries standard extras first (modern apps), falls back to RemoteViews inflation (legacy).
     */
    private fun extractTexts(notification: Notification): List<String> {
        val extras = notification.extras ?: return emptyList()

        // Modern notifications: extract from standard extras
        val texts = buildList {
            extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.takeIf { it.isNotBlank() }?.let(::add)
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }?.let(::add)
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.takeIf { it.isNotBlank() }?.let(::add)
        }
        if (texts.isNotEmpty()) return texts

        // Legacy: inflate custom RemoteViews
        @Suppress("DEPRECATION")
        notification.contentView?.let { remoteViews ->
            try {
                val applied = remoteViews.apply(this, null)
                val root = applied.rootView as? ViewGroup ?: return@let
                val inflated = root.collectVisibleText()
                if (inflated.isNotEmpty()) return inflated
            } catch (e: Exception) {
                aapsLogger.debug(LTag.BGSOURCE, "RemoteViews inflation failed: ${e.message}")
            }
        }

        return emptyList()
    }
}

/**
 * Recursively collect text from all visible TextViews in a ViewGroup hierarchy.
 */
private fun ViewGroup.collectVisibleText(): List<String> = buildList {
    for (i in 0 until childCount) {
        val child = getChildAt(i)
        if (child.visibility != View.VISIBLE) continue
        when (child) {
            is TextView -> child.text?.toString()?.takeIf { it.isNotBlank() }?.let(::add)
            is ViewGroup -> addAll(child.collectVisibleText())
        }
    }
}
