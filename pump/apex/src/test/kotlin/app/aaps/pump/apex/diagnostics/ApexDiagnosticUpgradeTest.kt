package app.aaps.pump.apex.diagnostics

import android.content.Context
import app.aaps.core.interfaces.telemetry.LegacyApexRecords
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*

class ApexDiagnosticUpgradeTest {
    abstract class LegacyContext : Context(), LegacyApexRecords

    @Test fun migratedDiagnosticsStayPrivateAndTheLegacyCacheIsReadOnly() {
        val key = StringNonKey.ApexLastDiagnostic
        assertFalse(key.exportable)
        assertNull(key.sync)
        val context = mock<LegacyContext>()
        whenever(context.applicationContext).thenReturn(context)
        whenever(context.legacyApexAttempt()).thenReturn(
            """{"timestamp":5,"requestType":"fixture","requestedAmount":0,"result":"previous"}"""
        )
        val settings = mock<Preferences>()
        val tracker = ApexTherapyAttemptTracker(context, settings, mock())
        assertEquals("previous",tracker.current()?.result)
        tracker.record("fixture",0.0,result = "latest")
        val saved = argumentCaptor<String>()
        verify(settings).put(eq(key), saved.capture())
        whenever(settings.getIfExists(key)).thenReturn(saved.firstValue)
        assertEquals("latest",ApexTherapyAttemptTracker(context, settings, mock()).current()?.result)
        whenever(settings.getIfExists(key)).thenReturn("broken")
        assertNull(ApexTherapyAttemptTracker(context, settings, mock()).current())
        verify(context,times(1)).legacyApexAttempt()
        verify(context, never()).legacyActivityReceipts()
    }
}
