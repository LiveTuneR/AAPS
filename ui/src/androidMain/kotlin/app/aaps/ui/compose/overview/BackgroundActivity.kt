package app.aaps.ui.compose.overview

import android.content.Context
import android.os.SystemClock
import app.aaps.core.data.diagnostics.EnergyRuntimeCounters
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.interfaces.telemetry.TherapyEventType
import app.aaps.core.interfaces.telemetry.TherapyTelemetryOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Called on the existing app tick. No alarm, foreground service, network or wake lock. */
object BackgroundActivity {
    private val gate = ActivityReadGate()
    private var reader: SamsungActivityReader? = null
    private var initialized = false
    internal enum class Status { OFF, WAITING, READ, DENIED, ERROR }
    internal data class State(val status: Status = Status.OFF, val readAt: Long = 0L) {
        val enabled get() = status == Status.WAITING || status == Status.READ || status == Status.ERROR
    }
    private val state = MutableStateFlow(State())
    internal val updates = state.asStateFlow()

    @Synchronized internal fun set(preferences: Preferences, enabled: Boolean, denied: Boolean = false) {
        preferences.put(BooleanNonKey.OverviewSamsungShadow, enabled)
        initialized = true
        reader = if (enabled) SamsungActivityReader() else null
        state.value = State(when {
            enabled -> Status.WAITING
            denied -> Status.DENIED
            else -> Status.OFF
        })
        gate.reset()
    }

    @Synchronized private fun active(preferences: Preferences): SamsungActivityReader? {
        if (!initialized) {
            if (preferences.get(BooleanNonKey.OverviewSamsungShadow)) {
                reader = SamsungActivityReader()
                state.value = State(Status.WAITING)
            }
            initialized = true
        }
        return reader
    }

    fun tick(context: Context, scope: CoroutineScope, preferences: Preferences) {
        val current = active(preferences) ?: return
        val started = SystemClock.elapsedRealtime()
        if (!gate.begin(started)) return
        scope.launch(Dispatchers.IO) {
            try {
                EnergyRuntimeCounters.add("activity.hc.reads")
                val result = withTimeoutOrNull(12_000) { Result.success(current.read(context)) }
                    ?: error("Activity read timeout")
                currentCoroutineContext().ensureActive()
                synchronized(this@BackgroundActivity) {
                    if (current !== reader) return@launch
                    val now = System.currentTimeMillis()
                    state.value = State(Status.READ, now)
                    val window = result.getOrThrow() ?: return@launch
                    val data = JSONObject().put("source", "SAMSUNG_HEALTH")
                        .put("activityState", "HISTORY_WINDOW").put("usedForDosing", false)
                        .put("receivedAt", now).put("windowMs", ActivityHistory.WINDOW)
                        .put("stepOverlap", window.overlap)
                        .put("steps", window.steps).put("stepAt", window.stepAt)
                        .put("bpm", window.bpm).put("heartAt", window.heartAt)
                    (context as? TherapyTelemetryOwner)?.therapyTelemetry?.record(TherapyEventType.ACTIVITY, data)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                synchronized(this@BackgroundActivity) { if (current === reader) set(preferences, false, denied = true) }
            } catch (_: Exception) {
                failed(current)
            } catch (_: LinkageError) {
                failed(current)
            }
        }.invokeOnCompletion {
            EnergyRuntimeCounters.duration("activity.hc.read", SystemClock.elapsedRealtime() - started)
            gate.finish()
        }
    }

    @Synchronized private fun failed(current: SamsungActivityReader) {
        if (reader !== current) return
        reader = SamsungActivityReader()
        state.value = State(Status.ERROR)
        EnergyRuntimeCounters.add("activity.hc.errors")
    }
}
