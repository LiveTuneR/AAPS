package app.aaps.wear.data

import app.aaps.core.interfaces.rx.weardata.EventData
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class FaceContentTest {
    private val now = 1_798_000_020_000L
    private val initial = ComplicationData()
    private val sample = initial.bgData.copy(timeStamp = now, sgv = 123.0, sgvString = "123", delta = "+1")
    private val graph = EventData.GraphData(arrayListOf(sample))
    private val treatments = initial.treatmentData.copy(predictions = arrayListOf(sample))
    private val shown = initial.copy(bgData = sample, graphData = graph, treatmentData = treatments, lastUpdateTimestamp = now)

    @Test fun identicalBgsOnlyCollapseWithinTheBurstForTheirOwnDataset() {
        for (index in 0..2) {
            val bg = sample.copy(dataset = index)
            val stored = initial.withBg(bg, now)
            assertThat(stored.withBg(bg.copy(), now+4999)).isSameInstanceAs(stored)
            assertThat(stored.withBg(bg.copy(), now+5000)).isNotSameInstanceAs(stored)
            assertThat(stored.withBg(bg.copy(delta = "-3"), now)).isNotEqualTo(stored)
            assertThat(stored.withBg(bg.copy(sgv = 111.0), now)).isNotEqualTo(stored)
            assertThat(stored.withBg(bg.copy(dataset = (index + 1) % 3), now)).isNotEqualTo(stored)
        }
    }

    @Test fun correctionsAtTheSameTimeRemainVisibleOnBothWatchFacesAndTheChart() {
        for (next in listOf(sample.copy(sgv=124.0), sample.copy(delta="-2"), sample.copy(slopeArrow="up"),
            sample.copy(avgDeltaMgdl=2.1),sample.copy(high=180.0), sample.copy(sgvString="124"))) {
            assertThat(next).isEqualTo(sample) // marker identity alone loses the correction
            assertThat(shown.sameFaceContent(shown.copy(bgData = next))).isFalse()
            val corrected = shown.withGraph(EventData.GraphData(arrayListOf(next)), now)
            assertThat(shown.sameFaceContent(corrected)).isFalse()
            assertThat(corrected).isNotEqualTo(shown)
            val prediction = shown.withTreatments(treatments.copy(predictions = arrayListOf(next)), now)
            assertThat(shown.sameFaceContent(prediction)).isFalse()
            assertThat(prediction).isNotEqualTo(shown)
        }
    }

    @Test fun repeatedHistoryInsideOneSyncDoesNotWriteAgainAndHeartbeatStillWorks() {
        assertThat(shown.withGraph(graph,now+1)).isSameInstanceAs(shown)
        assertThat(shown.withTreatments(treatments,now+1)).isSameInstanceAs(shown)
        val later = shown.withGraph(graph, now+5000)
        assertThat(later.lastUpdateTimestamp).isEqualTo(now+5000)
        assertThat(shown.sameFaceContent(later)).isTrue()
        assertThat(shown.sameFaceContent(shown.copy(statusData = shown.statusData.copy(battery="42")))).isFalse()
        assertThat(shown.sameFaceContent(shown.copy(bgData1 = sample))).isFalse()
        assertThat(shown.sameFaceContent(shown.copy(bgData2 = sample))).isFalse()
    }
}
