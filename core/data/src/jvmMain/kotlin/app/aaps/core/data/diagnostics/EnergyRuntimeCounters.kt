package app.aaps.core.data.diagnostics

/** Process-local bounded observations. No threads, timers, disk writes or therapy decisions. */
object EnergyRuntimeCounters {
    private val started = System.nanoTime()
    // Not a device identifier. A fresh value prevents comparing counters across process deaths.
    private val intervalId by lazy { java.util.UUID.randomUUID().toString() }
    private val counters = linkedMapOf<String, Long>()
    private val durations = linkedMapOf<String, Window>()
    private class Window {
        val values = LongArray(2048)
        var count = 0
        var cursor = 0
        var totalCount = 0L
        var totalMs = 0L
        var maxMs = 0L
        fun add(ms: Long) {
            values[cursor] = ms; cursor = (cursor + 1) % values.size
            count = minOf(count + 1, values.size); totalCount++; totalMs += ms; maxMs = maxOf(maxMs, ms)
        }
        fun freeze() = FrozenWindow(values.copyOf(count), totalCount, totalMs, maxMs)
    }
    private class FrozenWindow(val values: LongArray, val totalCount: Long, val totalMs: Long, val maxMs: Long) {
        fun snapshot(): Map<String, Any> {
            values.sort()
            val sorted = values
            val count = sorted.size
            fun percentile(p: Double) = if (count == 0) 0L else sorted[((count - 1) * p).toInt()]
            return mapOf("count" to totalCount, "totalMs" to totalMs, "maxMs" to maxMs,
                "windowSamples" to count, "p50Ms" to percentile(.50), "p95Ms" to percentile(.95), "p99Ms" to percentile(.99))
        }
    }
    @Synchronized fun add(key: String, value: Long = 1) {
        if (key in counters || counters.size < 256) counters[key] = (counters[key] ?: 0) + value
    }
    @Synchronized fun duration(key: String, ms: Long) {
        if (key in durations || durations.size < 32) durations.getOrPut(key) { Window() }.add(ms.coerceAtLeast(0))
    }
    fun snapshot(): Map<String, Any> {
        val (elapsed, counts, windows) = synchronized(this) {
            Triple((System.nanoTime() - started) / 1_000_000, counters.toMap(), durations.mapValues { it.value.freeze() })
        }
        // Sorting a full export must not hold up the receiver and telemetry writer.
        return mapOf(
            "intervalId" to intervalId, "elapsedMs" to elapsed,
            "counters" to counts, "durations" to windows.mapValues { it.value.snapshot() },
            "coverage" to "process lifetime; duration percentiles use the latest 2048 samples; CPU from Perfetto, not coroutine thread time")
    }
}
