package app.aaps.implementation.telemetry

import app.aaps.core.interfaces.pump.PumpDiagnostics
import app.aaps.core.interfaces.pump.snapshotOrNull
import org.json.JSONObject

/** Explicit allowlist. Never serialize the driver, its operation journal, or transport messages. */
internal fun JSONObject.withDriverSnapshot(provider: PumpDiagnostics?): JSONObject {
    val snapshot = provider?.snapshotOrNull() ?: return this
    return put("linkState", snapshot.linkState.name)
        .put("queuedCommands", snapshot.queuedCommands)
        .put("pendingAgeMs", snapshot.pendingAgeMs ?: JSONObject.NULL)
        .put("progressAgeMs", snapshot.progressAgeMs ?: JSONObject.NULL)
        .put("firmware", snapshot.firmware?.toString() ?: JSONObject.NULL)
        .put("protocol", snapshot.protocol?.toString() ?: JSONObject.NULL)
        .put("bolusReconciliationRequired", snapshot.bolusReconciliationRequired)
}
