package app.aaps.implementation.notifications

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationAction
import app.aaps.core.interfaces.notifications.NotificationHandle
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.notifications.SystemNotificationPlatform
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventMobileToWear
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.CoreUiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

/**
 * The notification registry, with nothing platform specific in it.
 *
 * This is the half of notification handling that is the same everywhere: which notifications are
 * live, which replaces which, when they expire, and which alarm owns the sound. The system tray and
 * the audio are reached through [SystemNotificationPlatform]. The watch is told which alarm sounds
 * ([EventData.AlarmRinging]) and when it stops, so it can tell why the phone makes a sound.
 *
 * Both platforms use this now. `NotificationManagerImpl` is gone: Android keeps its channel,
 * receiver and `NotificationCompat` code in `AndroidSystemNotificationPlatform`, and iOS in
 * `IosSystemNotificationPlatform`. There is one registry.
 */
class CommonNotificationManager(
    private val aapsLogger: AAPSLogger,
    private val rh: TextResolver,
    private val platform: SystemNotificationPlatform,
    private val rxBus: RxBus,
    scope: CoroutineScope
) : NotificationManager {

    private val _notifications = MutableStateFlow<List<AapsNotification>>(emptyList())
    override val notifications: StateFlow<List<AapsNotification>> = _notifications.asStateFlow()

    /**
     * Guards every read-modify-write of [_notifications].
     *
     * The Android class says this with `@Synchronized`, which does not exist in common code. The
     * lock is not reentrant, so private helpers state in their own docs that the caller must hold
     * it - they never take it themselves.
     */
    private val lock = AapsLock()

    /** instanceKey of the URGENT alarm currently owning the audio, or null when silent. */
    private var soundingKey: Int? = null
    private var soundingTone: AlarmSound? = null
    private var wearKey: Int? = null
    private var wearText: String? = null
    private var retryAudio = false
    private var retryWear = false
    private val retryCards = mutableSetOf<Int>()

    /** Only ever touched under [lock], so a plain Int is enough. */
    private var nextInstanceKey = 10_000

    init {
        platform.onDismissed { instanceKey -> dismiss(NotificationHandle(instanceKey)) }

        // Periodic cleanup for expiration when no new posts arrive.
        scope.launch {
            while (true) {
                delay(30_000L)
                cleanUp()
            }
        }
    }

    override fun cleanUp() = lock.withLock {
        removeExpired()
        // One retry on the existing cleanup tick. Reconcile against current state so a
        // dismissed alert cannot come back and a replacement cannot be cancelled by mistake.
        if (retryCards.isNotEmpty()) {
            for (key in retryCards) {
                val current = _notifications.value.firstOrNull { it.instanceKey == key }
                attempt("retry card") {
                    if (current != null) showCard(current) else platform.cancel(key)
                }
            }
            retryCards.clear()
        }
        if (retryAudio || retryWear) refreshAlarmSound()
    }

    private inline fun attempt(operation: String, action: () -> Unit): Boolean = try {
        action()
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        aapsLogger.error(LTag.NOTIFICATION, "Could not $operation", error)
        false
    }

    private fun showCard(notification: AapsNotification) {
        val urgent = notification.level == NotificationLevel.URGENT
        platform.show(notification, rh.gs(if (urgent) CoreUiStrings.urgent_alarm else CoreUiStrings.info))
    }

    override fun post(
        id: NotificationId,
        text: String,
        level: NotificationLevel,
        validMinutes: Int,
        sound: AlarmSound?,
        actions: List<NotificationAction>,
        validityCheck: (() -> Boolean)?
    ): NotificationHandle {
        val now = now()
        return postInternal(
            id = id, text = text, level = level,
            date = now,
            validTo = if (validMinutes > 0) now + validMinutes.toLong().minutes.inWholeMilliseconds else 0L,
            sound = sound, actions = actions, validityCheck = validityCheck
        )
    }

    override fun post(
        id: NotificationId,
        text: String,
        level: NotificationLevel,
        date: Long,
        validTo: Long,
        sound: AlarmSound?,
        actions: List<NotificationAction>,
        validityCheck: (() -> Boolean)?
    ): NotificationHandle =
        postInternal(
            id = id, text = text, level = level,
            date = date, validTo = validTo,
            sound = sound, actions = actions, validityCheck = validityCheck
        )

    override fun post(
        id: NotificationId,
        textRef: TextRef,
        level: NotificationLevel,
        validMinutes: Int,
        date: Long,
        validTo: Long,
        sound: AlarmSound?,
        actions: List<NotificationAction>,
        validityCheck: (() -> Boolean)?
    ): NotificationHandle =
        postInternal(
            id = id, text = rh.gs(textRef), level = level,
            date = date,
            validTo = if (validMinutes > 0) date + validMinutes.toLong().minutes.inWholeMilliseconds else validTo,
            sound = sound, actions = actions, validityCheck = validityCheck
        )

    private fun postInternal(
        id: NotificationId,
        text: String,
        level: NotificationLevel,
        date: Long,
        validTo: Long,
        sound: AlarmSound?,
        actions: List<NotificationAction>,
        validityCheck: (() -> Boolean)?
    ): NotificationHandle = lock.withLock {
        // Clean up expired notifications piggyback on writes.
        removeExpired()

        val current = _notifications.value.toMutableList()
        val instanceKey: Int
        if (id.allowMultiple) {
            instanceKey = nextInstanceKey++
        } else {
            instanceKey = id.ordinal
            // Cancel just the replaced notification's own sound, not any other concurrent alarm.
            current.filter { it.id == id }.forEach { cancelSystemNotification(it) }
            current.removeAll { it.id == id }
        }

        val notification = AapsNotification(
            id = id,
            instanceKey = instanceKey,
            text = text,
            level = level,
            date = date,
            validTo = validTo,
            sound = sound,
            actions = actions,
            validityCheck = validityCheck
        )
        current.add(notification)
        current.sortBy { it.level.priority }
        _notifications.value = current

        // The platform gets the whole notification and decides what, if anything, to show.
        if (attempt("show alarm card") { showCard(notification) }) retryCards.remove(instanceKey)
        else retryCards.add(instanceKey)
        refreshAlarmSound()

        aapsLogger.debug(LTag.NOTIFICATION, "Notification posted: [${id.name}] $level")
        NotificationHandle(instanceKey)
    }

    override fun dismiss(id: NotificationId) = lock.withLock {
        removeMatching("Notification dismissed: ${id.name}") { it.id == id }
    }

    override fun dismiss(handle: NotificationHandle) = lock.withLock {
        removeMatching("Notification dismissed by handle: ${handle.instanceKey}") { it.instanceKey == handle.instanceKey }
    }

    /**
     * Silence and dismiss every active audible alarm - the global "mute all" path.
     *
     * Drops every audible URGENT notification so [refreshAlarmSound] falls to silence, then clears
     * whatever the platform is still showing for them. Non-audible notifications are left alone.
     */
    override fun muteAllAlarms() = lock.withLock {
        val current = _notifications.value
        val audible = current.filter { it.level == NotificationLevel.URGENT && it.sound != null }
        if (audible.isNotEmpty()) {
            audible.forEach { cancelSystemNotification(it) }
            _notifications.value = current - audible.toSet()
        }
        refreshAlarmSound()
        attempt("cancel alarm cards") { platform.cancelAll() }
        aapsLogger.debug(LTag.NOTIFICATION, "Muted all alarms")
    }

    /** Caller must hold [lock]. */
    private fun removeMatching(logLine: String, predicate: (AapsNotification) -> Boolean) {
        val current = _notifications.value
        val removed = current.filter(predicate)
        if (removed.isEmpty()) return
        removed.forEach { cancelSystemNotification(it) }
        _notifications.value = current - removed.toSet()
        refreshAlarmSound()
        aapsLogger.debug(LTag.NOTIFICATION, logLine)
    }

    /** Caller must hold [lock]. */
    private fun removeExpired() {
        val now = now()
        val current = _notifications.value
        val expired = current.filter { n ->
            (n.validTo != 0L && n.validTo < now) || n.validityCheck?.let { check ->
                // An unavailable validity source cannot silently dismiss this alarm or end
                // the cleanup coroutine for all the other notifications.
                var invalid = false
                attempt("check notification validity") { invalid = !check() }
                invalid
            } == true
        }
        if (expired.isEmpty()) return
        expired.forEach { n ->
            cancelSystemNotification(n)
            aapsLogger.debug(LTag.NOTIFICATION, "Notification expired: ${n.id}")
        }
        _notifications.value = current - expired.toSet()
        refreshAlarmSound()
    }

    private fun cancelSystemNotification(n: AapsNotification) {
        val key = n.instanceKey
        if (attempt("cancel alarm card") { platform.cancel(key) }) retryCards.remove(key)
        else retryCards.add(key)
    }

    /**
     * Re-evaluate which alarm owns the sound.
     *
     * The newest active URGENT notification carrying a sound owns it. Replacing a single "currently
     * sounding" slot is what makes concurrent alarms hand off correctly: dismissing the audible one
     * promotes the next remaining one instead of going silent.
     *
     * The watch follows the same slot: it is told of the alarm that takes the sound, and of silence. These alarms
     * cannot be muted from the watch: the phone has only Dismiss for them, and they come back by themselves while
     * their cause lasts.
     *
     * Caller must hold [lock].
     */
    private fun refreshAlarmSound() {
        val top = _notifications.value
            .filter { it.level == NotificationLevel.URGENT && it.sound != null }
            .maxByOrNull { it.date }
        // Only acknowledge successful dispatch. Phone audio and the Wear message must not
        // suppress each other when a notification service is momentarily unavailable.
        if (retryAudio || top?.instanceKey != soundingKey || top?.sound != soundingTone) {
            retryAudio = !attempt("change alarm sound") {
                platform.setAudibleAlarm(top?.instanceKey, top?.sound)
                soundingKey = top?.instanceKey
                soundingTone = top?.sound
            }
        }
        if (retryWear || top?.instanceKey != wearKey || top?.text != wearText) {
            retryWear = !attempt("update Wear alarm") {
                val message = if (top == null) EventData.AlarmStopped(now())
                    else EventData.AlarmRinging(now(), title = rh.gs(CoreUiStrings.urgent_alarm), status = top.text, canMute = false)
                rxBus.send(EventMobileToWear(message))
                wearKey = top?.instanceKey
                wearText = top?.text
            }
        }
    }

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()
}
