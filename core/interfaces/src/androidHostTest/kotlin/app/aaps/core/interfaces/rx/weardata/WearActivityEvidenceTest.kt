package app.aaps.core.interfaces.rx.weardata

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Test

@OptIn(ExperimentalSerializationApi::class)
class WearActivityEvidenceTest {
    private val now = 1_000_000L
    private val watch = WearActivityEvidence()
    private fun heart(at: Long = now - 1000, bpm: Double = 81.0, node: String = "watch") =
        EventData.ActionHeartRate(60_000, now, bpm, "model", at).also { it.sourceNodeId = node }
    private fun step(duration: Long = 300_000, at: Long = now - 500) =
        EventData.ActionStepsRate(duration, now, 12, 21, 33, 42, 43, 61, "model", at).also { it.sourceNodeId = "watch" }

    @Test fun noWorkoutNoDoubleCountNoSyntheticFreshness() {
        assertThat(watch.accept(heart(),now)).isNotNull()
        val accepted = listOf(5,10,15,30,60,180).mapNotNull { watch.accept(step(it * 60000L),now) }
        assertThat(accepted.single().value).isEqualTo(12.0)
        assertThat(watch.accept(step(),now+5)).isNull()
        assertThat(watch.accept(heart(now-2000),now+30000)).isNull()
        assertThat(watch.state.value.fresh(now).heart?.value).isEqualTo(81.0)
        assertThat(watch.state.value.fresh(now+120000)).isEqualTo(WearActivityEvidence.Snapshot())
        assertThat(watch.accept(heart(now-10,node="other"),now)).isNotNull()
        assertThat(watch.state.value.step).isNull()
        watch.clear()
        assertThat(watch.state.value.heart).isNull()
    }

    @Test fun unknownLateFutureOrInvalidPacketsAreNotMovement() {
        for (msg in listOf(heart(0),heart(now+1),heart(now-121000),heart(bpm=Double.NaN),heart(node=""),
            step(at=0),step(at=now+1000),step(at=now-120001))) {
            assertThat(watch.accept(msg,now)).isNull()
        }
        assertThat(watch.state.value).isEqualTo(WearActivityEvidence.Snapshot())
    }

    @Test fun recentPulseReferenceMovementAndRecoveryNeedTheSameWatch() {
        fun feed(minute: Int, bpm: Double, node: String = "watch"): WearActivityEvidence.Snapshot {
            val t = now + minute * 60_000L
            watch.accept(heart(t, bpm, node).copy(timestamp = t).also { it.sourceNodeId = node }, t)
            return watch.state.value.fresh(t)
        }
        repeat(5) { assertThat(feed(it, 70.0).reference).isNull() }
        val high = feed(5, 95.0)
        assertThat(high.reference).isEqualTo(70)
        assertThat(high.motion).isEqualTo(WearActivityEvidence.Motion.PULSE_ONLY)
        val at = now + 301_000L
        watch.accept(step(at = at).copy(timestamp = at).also { it.sourceNodeId = "watch" }, at)
        assertThat(watch.state.value.fresh(at).motion).isEqualTo(WearActivityEvidence.Motion.STEP_AND_PULSE)
        assertThat(feed(8, 76.0).motion).isEqualTo(WearActivityEvidence.Motion.RECOVERY)
        assertThat(feed(9, 100.0, "other").motion).isEqualTo(WearActivityEvidence.Motion.INSUFFICIENT)
        assertThat(watch.state.value.reference).isNull()
    }

    @Test fun oldSignalsAndRepeatedWindowsDoNotBecomeRestOrNewMovement() {
        watch.accept(step(), now)
        assertThat(watch.state.value.motion).isEqualTo(WearActivityEvidence.Motion.STEP)
        assertThat(watch.state.value.fresh(now + 120_000L).motion).isEqualTo(WearActivityEvidence.Motion.INSUFFICIENT)
        repeat(10) { watch.accept(heart(at = now + it, bpm = 70.0).copy(timestamp = now + it)
            .also { it.sourceNodeId = "watch" }, now + it) }
        assertThat(watch.state.value.reference).isNull()
    }

    // Mirror the original payload, including the inherited field and the sealed wire names.
    @Serializable private sealed class Old {
        var sourceNodeId = ""
        @Serializable @SerialName("app.aaps.core.interfaces.rx.weardata.EventData.ActionHeartRate")
        data class Pulse(val duration: Long, val timestamp: Long, val beatsPerMinute: Double, val device: String) : Old()
        @Serializable @SerialName("app.aaps.core.interfaces.rx.weardata.EventData.ActionStepsRate")
        data class Walk(val duration: Long, val timestamp: Long, val steps5min: Int, val steps10min: Int, val steps15min: Int,
                        val steps30min: Int, val steps60min: Int, val steps180min: Int, val device: String) : Old()
    }

    @Test fun oldAndNewWatchesAndPhonesKeepTheOriginalPayload() {
        val oldPulse = Old.Pulse(60_000, now, 81.0, "model")
        val oldWalk = Old.Walk(300_000, now, 12, 21, 33, 42, 43, 61, "model")
        assertThat(ProtoBuf.decodeFromByteArray(Old.serializer(), heart().serializeByte())).isEqualTo(oldPulse)
        assertThat(ProtoBuf.decodeFromByteArray(Old.serializer(), step().serializeByte())).isEqualTo(oldWalk)
        val fromOldPulse=EventData.deserializeByte(ProtoBuf.encodeToByteArray(Old.serializer(), oldPulse))
        val fromOldWalk=EventData.deserializeByte(ProtoBuf.encodeToByteArray(Old.serializer(), oldWalk))
        assertThat(fromOldPulse).isEqualTo(heart(0))
        assertThat(fromOldWalk).isEqualTo(step(at=0))
        listOf(heart(),step()).forEach {
            assertThat(EventData.deserializeByte(it.serializeByte())).isEqualTo(it)
            assertThat(EventData.deserialize(it.serialize())).isEqualTo(it)
        }
    }
}
