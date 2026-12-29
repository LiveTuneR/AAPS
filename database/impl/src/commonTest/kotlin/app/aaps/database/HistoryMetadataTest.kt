package app.aaps.database

import app.aaps.database.entities.APSResult
import app.aaps.database.entities.GlucoseValue
import app.aaps.database.entities.TherapyEvent
import app.aaps.database.entities.UserEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class HistoryMetadataTest {
    private val converter = Converters()

    @Test fun allKnownHistoryLabelsStillRoundTrip() = with(converter) {
        UserEntry.Action.entries.forEach { assertEquals(it, toAction(fromAction(it))) }
        GlucoseValue.TrendArrow.entries.forEach { assertEquals(it, toTrendArrow(fromTrendArrow(it))) }
        TherapyEvent.Type.entries.forEach { assertEquals(it, toTherapyEventType(fromTherapyEventType(it))) }
        TherapyEvent.Location.entries.forEach { assertEquals(it, toTherapyEventLocation(fromTherapyEventLocation(it))) }
        TherapyEvent.Arrow.entries.forEach { assertEquals(it, toTherapyEventArrow(fromTherapyEventArrow(it))) }
        TherapyEvent.MeterType.entries.forEach { assertEquals(it, toGlucoseType(fromGlucoseType(it))) }
        APSResult.Algorithm.entries.forEach { assertEquals(it, toAlgorithm(fromAlgorithm(it))) }
    }

    @Test fun futureMetadataDoesNotHideAdjacentRowsOrInventADirection() = with(converter) {
        assertEquals(UserEntry.Action.UNKNOWN, toAction("FUTURE"))
        assertEquals(GlucoseValue.TrendArrow.NONE, toTrendArrow("FUTURE"))
        assertEquals(TherapyEvent.Type.NONE, toTherapyEventType("FUTURE"))
        assertEquals(TherapyEvent.Location.NONE, toTherapyEventLocation("FUTURE"))
        assertEquals(TherapyEvent.Arrow.NONE, toTherapyEventArrow("FUTURE"))
        assertNull(toGlucoseType("FUTURE"))
        assertNull(toAction(null))
        assertNull(toTrendArrow(null))
        assertNull(toAlgorithm(null))
        assertEquals(listOf(APSResult.Algorithm.SMB, APSResult.Algorithm.UNKNOWN, APSResult.Algorithm.AUTO_ISF),
            listOf("SMB", "FUTURE", "AUTO_ISF").map(::toAlgorithm))
    }

    @Test fun noSilentReplacementForUnknownTherapyFields() {
        assertFailsWith<IllegalArgumentException> { converter.toBolusType("FUTURE") }
        assertFailsWith<IllegalArgumentException> { converter.toTBRType("FUTURE") }
        assertFailsWith<IllegalArgumentException> { converter.toRunningModeMode("FUTURE") }
        assertFailsWith<IllegalArgumentException> { converter.toGlucoseUnit("FUTURE") }
        assertFailsWith<IllegalArgumentException> { converter.toTempTargetReason("FUTURE") }
    }
}
