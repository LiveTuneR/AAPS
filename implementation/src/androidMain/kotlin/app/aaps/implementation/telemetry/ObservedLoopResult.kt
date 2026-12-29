package app.aaps.implementation.telemetry

import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.telemetry.TherapyEventType
import app.aaps.core.interfaces.telemetry.TherapyTelemetry
import org.json.JSONObject

/**
 * Both GUI updates and APS events are asynchronous. Join only an identical request
 * and its clone sharing the same raw result. A missing event remains unknown.
 * Nothing here starts a calculation, calls a pump or changes a LastRun.
 */
internal class ObservedLoopResult(private val telemetry: TherapyTelemetry) {
    private var request: APSResult? = null
    private var key = ""
    private var constraintsSeen = false
    private var resultSeen = false

    @Synchronized
    fun calculation(value: APSResult, correlation: String) {
        request = value
        key = correlation
        constraintsSeen = false
        resultSeen = false
    }

    @Synchronized
    fun observe(run: Loop.LastRun?) {
        val expected = request ?: return
        if (run == null || run.request !== expected || resultSeen) return
        val checked = run.constraintsProcessed ?: return
        val at = run.lastAPSRun
        if (at < expected.date || checked.rawData() !== expected.rawData() || checked.smbConstraint == null) return
        val proposed = expected.smb
        val constrained = checked.smb
        val rate = checked.rate
        val result = run.smbSetByPump
        val requested = run.lastSMBRequest
        val enacted = run.lastSMBEnact
        if (run.request !== expected || run.constraintsProcessed !== checked || run.lastAPSRun != at) return

        // A no-SMB calculation is already in APS_DECISION. Do not force a second
        // durable write on every CGM minute merely to record another zero.
        if (!proposed.isFinite() || !constrained.isFinite() || (proposed <= 0.0 && constrained <= 0.0)) return
        if (!constraintsSeen) {
            constraintsSeen = true
            telemetry.record(TherapyEventType.CONSTRAINT, JSONObject()
                .put("source", "LOOP_LAST_RUN").put("decisionTimestamp", expected.date)
                .put("smbRequested", proposed).put("smbConstrained", constrained)
                .put("tbrConstrained", rate).put("durationMinutes", checked.duration), correlationId = key)
        }
        // A placeholder, a rejected attempt or a GUI refresh is not a delivery report.
        if (result == null || requested != at || enacted < at || enacted <= 0L || constrained <= 0.0 ||
            result.queued || result.cancelled || !(result.success || result.enacted)) return
        val delivered = result.bolusDelivered
        if (delivered <= 0.0 || !delivered.isFinite() || run.smbSetByPump !== result ||
            run.request !== expected || run.lastAPSRun != at || run.lastSMBEnact != enacted) return
        resultSeen = true
        telemetry.record(TherapyEventType.PUMP_RESULT, JSONObject()
            .put("source", "LOOP_LAST_RUN").put("commandType", "SMB").put("smbDelivered", delivered)
            .put("resultAt", enacted).put("success", result.success).put("enacted", result.enacted), correlationId = key)
    }
}
