package app.aaps.plugins.source.aidexble

import android.content.Context
import app.aaps.core.data.model.GV
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationHandle
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventRefreshOverview
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.StringNonPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcGenericCgm
import app.aaps.plugins.source.AbstractBgSourcePlugin
import app.aaps.plugins.source.R
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

internal enum class DirectSensorKey(override val key: String) : StringNonPreferenceKey {
    Transmitter("aidex_ble_transmitter"),
    SavedHistory("aidex_ble_history_cursor");

    override val defaultValue = ""
    override val exportable = false
}

internal fun nextMinute(cursor: String, start: Long): Int {
    if (cursor.substringBefore(':').toLongOrNull() != start) return 0
    return cursor.substringAfter(':', "").toIntOrNull()?.takeIf { it in 0..65534 }?.plus(1) ?: 0
}

internal fun retryDelay(failures: Int) = when (failures) {
    0 -> 15_000L
    1 -> 30_000L
    2 -> 60_000L
    3 -> 120_000L
    else -> 300_000L
}

@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(570)
@SingleIn(AppScope::class)
@Inject
class AiDexDirectPlugin(
    private val context: Context,
    rh: ResourceHelper,
    logger: AAPSLogger,
    preferences: Preferences,
    config: Config,
    private val notices: NotificationManager,
    private val db: PersistenceLayer,
    private val bus: RxBus
) : AbstractBgSourcePlugin(
    PluginDescription()
        .mainType(PluginType.BGSOURCE)
        .icon(IcGenericCgm)
        .pluginName(TextRef.AndroidRes(R.string.aidex_ble_title))
        .description(TextRef.AndroidRes(R.string.aidex_ble_description))
        .composeContent { AiDexScreen(it as AiDexDirectPlugin) }
        .preferencesVisibleInSimpleMode(false),
    DirectSensorKey.entries, logger, rh, preferences, config, notices
), BgSource {
    internal val screen = MutableStateFlow(AiDexViewState())
    private val radio = Mutex()
    private var running: Job? = null
    private var warning: NotificationHandle? = null
    @Volatile private var generation = 0L
    @Volatile private var started = false

    override fun hasSensorError() = screen.value.let {
        it.state !in setOf(AiDexState.LIVE, AiDexState.HISTORY) ||
            System.currentTimeMillis() - it.lastSample !in 0L..MAX_AGE_MS
    }

    override suspend fun onStart() {
        super.onStart()
        if (!isEnabled()) return
        started = true
        savedSerial().takeIf { it.isNotBlank() }?.let { connect(it) }
    }

    override suspend fun onStop() {
        started = false
        stopReader()?.join()
        super.onStop()
    }

    internal fun savedSerial() = preferences.get(DirectSensorKey.Transmitter)

    @Synchronized
    internal fun forget() {
        stopReader()
        preferences.remove(DirectSensorKey.SavedHistory)
        preferences.remove(DirectSensorKey.Transmitter)
    }

    @Synchronized
    private fun stopReader(): Job? {
        generation++
        val old = running
        old?.cancel()
        running = null
        warning?.let { notices.dismiss(it) }
        warning = null
        screen.value = AiDexViewState()
        return old
    }

    @Synchronized
    internal fun connect(serial: String) {
        if (!started || !isEnabled() || !isSelectedSensor(serial, serial)) return
        stopReader()
        if (serial != savedSerial()) preferences.remove(DirectSensorKey.SavedHistory)
        preferences.put(DirectSensorKey.Transmitter, serial)
        val token = generation
        screen.value = AiDexViewState(AiDexState.SEARCHING)
        running = pluginScope.launch(Dispatchers.IO) {
            radio.withLock { listen(serial, token) }
        }
    }

    private fun current(token: Long) = started && token == generation && isEnabled()

    @Synchronized
    private fun update(token: Long, view: AiDexViewState) {
        if (!current(token)) return
        screen.value = view
        when (view.state) {
            AiDexState.LIVE, AiDexState.HISTORY -> {
                warning?.let { notices.dismiss(it) }
                warning = null
            }
            AiDexState.SEARCHING, AiDexState.CONNECTING, AiDexState.PAIRING, AiDexState.WAITING, AiDexState.OFF -> Unit
            else -> if (warning == null) warning = notices.post(
                NotificationId.AIDEX_BLE_INTERRUPTED,
                context.getString(R.string.aidex_ble_warning, context.getString(view.state.message()))
            )
        }
    }

    private suspend fun listen(serial: String, token: Long) {
        var failures = 0
        while (currentCoroutineContext().isActive && current(token)) {
            val state = try {
                update(token, AiDexViewState(AiDexState.SEARCHING))
                val device = findSensor(context, serial)
                currentCoroutineContext().ensureActive()
                update(token, AiDexViewState(AiDexState.CONNECTING))
                AiDexRadio().use { link ->
                    withTimeout(60_000L) { link.open(context, device) }
                    val session = AiDexSession(
                        link, GlucoDroidClient(serial), System::currentTimeMillis, android.os.SystemClock::elapsedRealtime,
                        store = { rows, history -> persist(token, rows, history) },
                        publish = {
                            if (it.lastSample > 0) failures = 0
                            update(token, it)
                        },
                        resume = { nextMinute(preferences.get(DirectSensorKey.SavedHistory), it) },
                        checkpoint = { start, through ->
                            synchronized(this@AiDexDirectPlugin) {
                                if (current(token)) preferences.put(DirectSensorKey.SavedHistory, "$start:$through")
                            }
                        }
                    )
                    session.run()
                }
                AiDexState.NO_SIGNAL
            } catch (_: TimeoutCancellationException) {
                AiDexState.NO_SIGNAL
            } catch (e: CancellationException) {
                throw e
            } catch (e: SensorUnavailable) {
                e.problem
            } catch (_: SecurityException) {
                AiDexState.PERMISSION
            } catch (_: Exception) {
                AiDexState.NO_SIGNAL
            }
            if (!current(token)) return
            update(token, screen.value.copy(state = state))
            // A rejected pairing, unsupported device or permission issue needs a user action.
            if (state !in listOf(AiDexState.NO_SIGNAL, AiDexState.RADIO_OFF, AiDexState.STORAGE)) return
            delay(retryDelay(failures++))
        }
    }

    private suspend fun persist(token: Long, rows: List<GV>, history: Boolean) {
        currentCoroutineContext().ensureActive()
        if (!current(token)) throw CancellationException("Inactive CGM source")
        try {
            // Look up collisions only, including invalidated rows and readings below the graph
            // cutoff. No stored or deleted row is ever forwarded as an incoming measurement.
            val stored = db.getRecordedMinutesForReview(rows.first().timestamp - MINUTE_MS / 2, rows.last().timestamp + MINUTE_MS / 2)
            val fresh = missingMeasurements(rows, stored, history)
            if (fresh.isEmpty()) return
            currentCoroutineContext().ensureActive()
            if (!current(token)) throw CancellationException("CGM source changed")
            val result = db.insertCgmSourceData(Sources.Aidex, fresh, emptyList(), null)
            if (result.inserted.isNotEmpty() || result.updated.isNotEmpty())
                bus.send(EventRefreshOverview("AiDexDirectPlugin"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: SensorUnavailable) {
            throw e
        } catch (_: Exception) {
            throw SensorUnavailable(AiDexState.STORAGE)
        }
    }
}

/** Replay does not replace an older app's reading or write over a conflicting glucose value. */
internal fun missingMeasurements(rows: List<GV>, stored: List<GV>, history: Boolean = false): List<GV> {
    return rows.filter { row ->
        // A previous app may have rounded the same sensor minute by a few seconds. Do not
        // duplicate those points when switching sources. History never stops current data.
        val found = stored.filter { it.timestamp - row.timestamp in -(MINUTE_MS / 2) until MINUTE_MS / 2 }
        if (!history && found.any { !it.isValid || it.value != row.value }) throw SensorUnavailable(AiDexState.CONFLICT)
        found.isEmpty()
    }
}
