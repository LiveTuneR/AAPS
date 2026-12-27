package app.aaps.implementation.telemetry

import app.aaps.core.data.diagnostics.PumpDiagnosticState
import app.aaps.core.interfaces.pump.PumpDiagnostics
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class PumpDiagnosticSnapshotTest {

    @Test
    fun `only the declared operational fields reach the sanitized pump event`() {
        val provider = object : PumpDiagnostics {
            override fun readOnlyDiagnostics() = PumpDiagnosticState(
                PumpDiagnosticState.Link.HANDSHAKING, 2, null, 130L,
                PumpDiagnosticState.Version(3, 5), PumpDiagnosticState.Version(2, 0), true
            )
        }
        val clean = TelemetrySanitizer.clean(JSONObject().withDriverSnapshot(provider))
        assertEquals(
            setOf("linkState", "queuedCommands", "pendingAgeMs", "progressAgeMs", "firmware", "protocol", "bolusReconciliationRequired"),
            clean.keys().asSequence().toSet()
        )
        assertEquals("HANDSHAKING", clean.getString("linkState"))
        assertEquals(2, clean.getInt("queuedCommands"))
        assertTrue(clean.isNull("pendingAgeMs"))
        assertEquals(130L, clean.getLong("progressAgeMs"))
        assertEquals("3.5", clean.getString("firmware"))
        assertEquals("2.0", clean.getString("protocol"))
        assertTrue(clean.getBoolean("bolusReconciliationRequired"))
    }

    @Test
    fun `missing or unavailable driver diagnostics leave the normal event intact`() {
        val provider = object : PumpDiagnostics {
            override fun readOnlyDiagnostics(): PumpDiagnosticState = error("not available")
        }
        val data = JSONObject().put("connected", false)
        val before = data.toString()
        assertEquals(before, data.withDriverSnapshot(null).toString())
        assertEquals(before, data.withDriverSnapshot(provider).toString())
    }
}
