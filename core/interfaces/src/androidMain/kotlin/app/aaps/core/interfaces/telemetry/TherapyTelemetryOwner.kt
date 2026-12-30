package app.aaps.core.interfaces.telemetry

/** Android screen access to the application-scoped writer. */
interface TherapyTelemetryOwner {
    val therapyTelemetry: TherapyTelemetry
    suspend fun reviewFiles(fromUtc: Long, toUtc: Long): ReviewFiles = ReviewFiles()
}

/** Not a source of pump commands. Only invoked after a committed, newly inserted direct reading. */
interface LumiObservationOwner {
    fun onLumiCommit(head: app.aaps.core.data.model.GV, inserted: List<app.aaps.core.data.model.GV>)
}
