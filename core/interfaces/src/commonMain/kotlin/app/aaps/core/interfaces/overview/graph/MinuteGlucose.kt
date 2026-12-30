package app.aaps.core.interfaces.overview.graph

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import kotlin.coroutines.cancellation.CancellationException

/**
 * A display-only projection of an already committed CGM value. Never mutate the bucket or
 * present an interpolated point as a sensor measurement. Do not mask a calibration override.
 */
object MinuteGlucose {
    fun eligible(grid: InMemoryGlucoseValue?): Boolean =
        grid == null || (grid.sourceSensor == SourceSensor.AIDEX && grid.calibrated == null)

    suspend fun read(grid: InMemoryGlucoseValue?, query: suspend () -> GV?): GV? {
        if (!eligible(grid)) return null
        return try {
            query()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A failed display read must not stop subsequent notifications or overview updates.
            null
        }
    }

    fun startupFallback(stored: GV?): GV? = stored?.takeUnless { it.sourceSensor == SourceSensor.AIDEX }

    fun select(grid: InMemoryGlucoseValue?, stored: GV?, now: Long): GV? = stored?.takeIf {
        eligible(grid) && it.sourceSensor == SourceSensor.AIDEX && it.isValid && it.referenceId == null &&
            it.timestamp in 1..now && it.value.isFinite() && it.value > 0.0 &&
            // The upstream grid may round an existing observation forward by up to 30 seconds.
            (grid == null || it.timestamp >= grid.timestamp - 30_000L)
    }
}

data class SensorReadout(val sampleAt: Long, val gridAt: Long?, val gridText: String?)
