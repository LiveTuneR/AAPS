package app.aaps.wear

/** SensorEvent timestamps and elapsedRealtimeNanos use the same monotonic time base.
 * Missing time stays unknown. Never turn a delayed batch into a current observation.
 */
internal fun sensorWallTime(sampleNanos: Long, elapsedNanos: Long, wallNow: Long): Long {
    if (sampleNanos <= 0L || sampleNanos > elapsedNanos || wallNow <= 0L) return 0L
    return (wallNow - (elapsedNanos - sampleNanos) / 1_000_000L).coerceAtLeast(0L)
}
