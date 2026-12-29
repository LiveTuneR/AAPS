package app.aaps.core.interfaces.rx.weardata

import app.aaps.core.interfaces.rx.weardata.EventData.ActionStepsRate
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class StepWindowsTest {
    private val now = 1_798_000_020_000L
    private val original = listOf(5, 10, 15, 30, 60, 180).map {
        ActionStepsRate(it * 60_000L, now, 12, 21, 33, 42, 43, 61, "model", if (it == 5) now - 3000 else 0)
    }

    @Test fun compatiblePairSendsOneMessageAndReconstructsTheSameSixRecords() {
        val batch = StepWindows.forTransport(original, true)
        assertThat(batch).hasSize(1)
        val wire = batch.single().serialize()
        val decoded = EventData.deserialize(wire) as ActionStepsRate
        val rows = StepWindows.expand(decoded)
        assertThat(rows).containsExactlyElementsIn(original).inOrder()
        assertThat(rows.count { it.lastStepAt > 0 }).isEqualTo(1)
        val bytes = original.sumOf { it.serialize().encodeToByteArray().size }
        val compact = wire.encodeToByteArray().size
        assertThat(compact).isLessThan(bytes / 4)
        println("STEP_PAYLOAD oldBytes=$bytes newBytes=$compact")
    }

    @Test fun oldPhoneOrMissingPreferencesUsesUnchangedLegacyMessages() {
        val old = EventData.Preferences(now,false,true,100,100,1.0,1.0,1.0,5,10)
        assertThat(old.serialize()).doesNotContain("acceptsStepWindows")
        val phone = EventData.deserialize(old.serialize()) as EventData.Preferences
        assertThat(StepWindows.forTransport(original, phone.acceptsStepWindows)).isSameInstanceAs(original)
        assertThat(original.flatMap(StepWindows::expand)).containsExactlyElementsIn(original).inOrder()
        assertThat(original.first().serialize()).doesNotContain("allStepWindows")
        val new = EventData.deserialize(old.copy(acceptsStepWindows = true).serialize()) as EventData.Preferences
        assertThat(new.acceptsStepWindows).isTrue()
    }

    @Test fun incompleteOrMixedSamplesAreNeverCollapsedAndMalformedEnvelopeCannotMultiplyRows() {
        for (different in listOf(original.drop(1),original.reversed(),
            original.dropLast(1) + original.last().copy(timestamp=now-1),
            original.dropLast(1) + original.last().copy(steps10min=50))) {
            assertThat(StepWindows.forTransport(different,true)).isSameInstanceAs(different)
        }
        assertThat(StepWindows.expand(original.last().copy(allStepWindows=true))).isEmpty()
        assertThat(StepWindows.expand(original.first().copy(allStepWindows=true,timestamp=0L))).isEmpty()
    }

    @Test fun shadowObservationSeesTheSameNodeAndOnlyOneMeasurement() {
        val sample = StepWindows.forTransport(original, true).single().also { it.sourceNodeId = "watch" }
        val watch = WearActivityEvidence()
        assertThat(watch.accept(sample, now)).isNotNull()
        assertThat(watch.accept(sample, now)).isNull()
        assertThat(StepWindows.expand(sample).map { it.sourceNodeId }.distinct()).containsExactly("watch")
    }
}
