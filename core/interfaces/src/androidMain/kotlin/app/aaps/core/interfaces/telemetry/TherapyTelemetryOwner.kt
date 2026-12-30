package app.aaps.core.interfaces.telemetry

/** Android screen access to the application-scoped writer. */
interface TherapyTelemetryOwner {
    val therapyTelemetry: TherapyTelemetry
    suspend fun reviewFiles(fromUtc: Long, toUtc: Long): ReviewFiles = ReviewFiles()
}
