package app.aaps.ui.compose.stats

import android.content.Context
import android.content.ContextWrapper
import android.util.AtomicFile
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

/** A real AtomicFile inside a per-test folder. No production database, account or device. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryArchiveStorageTest {
    @get:Rule val folder = TemporaryFolder()

    private val first = Instant.parse("2020-03-01T04:00:00Z").toEpochMilli()
    private val last = Instant.parse("2020-03-01T10:46:00Z").toEpochMilli()
    private val points = (0..406).map { LumiPoint(first + it * 60_000L, 119.25 + it % 8) }

    private fun context(): Context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getNoBackupFilesDir(): File = folder.root
    }

    private fun native(index: Int) = GV(
        id = 100L + index, timestamp = points[index].time, dateCreated = points[index].time + 14_000L,
        isValid = true, sourceSensor = SourceSensor.AIDEX, value = points[index].value,
        raw = null, noise = null, trendArrow = TrendArrow.FLAT
    )

    private val anchors = listOf(native(0), native(406))

    private fun review(rows: List<GV> = anchors): List<GV> =
        HistoryArchive.forReview(context(), rows, first, last)

    private fun recoveries(rows: List<GV> = anchors) = review(rows).filter(HistoryArchive::isRecovered)

    @Test
    fun interruptedUpdateKeepsThePreviousArchiveAndRemovesTheTemporaryFile() {
        val plan = HistoryArchive.plan(anchors, points)
        HistoryArchive.save(context(), plan)
        val file = folder.root.listFiles()!!.single()
        val original = file.readBytes()
        val attempt = runCatching {
            AtomicFile(file).replaceReview { output ->
                output.write(byteArrayOf(1,2,3))
                error("interrupted write")
            }
        }
        assertThat(attempt.exceptionOrNull()).hasMessageThat().isEqualTo("interrupted write")
        assertThat(folder.root.listFiles()!!.single().readBytes()).isEqualTo(original)
        assertThat(recoveries()).hasSize(405)
        val revision = HistoryArchive.revision.value
        assertThat(HistoryArchive.save(context(), plan)).isEqualTo(0)
        assertThat(HistoryArchive.revision.value).isEqualTo(revision)
    }

    @Test
    fun persistsAndReviews405MinutesExactlyOnceThenClearsOnlyTheArchive() {
        val plan = HistoryArchive.plan(anchors, points)
        assertThat(plan.accepted).isEqualTo(405)
        assertThat(HistoryArchive.save(context(), plan)).isEqualTo(405)
        val file = folder.root.listFiles()!!.single()
        assertThat(file.length()).isGreaterThan(0L)
        val original = file.readBytes()
        assertThat(HistoryArchive.save(context(), plan)).isEqualTo(0)
        assertThat(file.readBytes()).isEqualTo(original)
        val all = review()
        assertThat(all).hasSize(407)
        assertThat(all.map { it.timestamp }).containsExactlyElementsIn(points.map { it.time }).inOrder()
        assertThat(all.map { it.value }).containsExactlyElementsIn(points.map { it.value }).inOrder()
        val recovered = recoveries()
        assertThat(recovered).hasSize(405)
        assertThat(recovered.all { it.id < 0 && it.raw == null && it.trendArrow == TrendArrow.NONE }).isTrue()
        assertThat(HistoryArchive.forReview(context(), anchors, points[17].time, points[20].time)
            .map { it.timestamp }).containsExactlyElementsIn(points.subList(17, 21).map { it.time }).inOrder()

        HistoryArchive.clear(context())
        assertThat(file.exists()).isFalse()
        assertThat(folder.root.listFiles()!!.isEmpty()).isTrue()
        assertThat(recoveries()).isEmpty()
        assertThat(review()).containsExactlyElementsIn(anchors).inOrder()
    }

    @Test
    fun newNativeDataInvalidatesBothOldBoundsAndTheWholeOldGap() {
        HistoryArchive.save(context(), HistoryArchive.plan(anchors, points))
        val inside = native(185)
        val nativeRows = anchors + inside
        assertThat(recoveries(nativeRows)).isEmpty()
        assertThat(review(nativeRows).map { it.timestamp }).containsExactly(first, inside.timestamp, last).inOrder()
        assertThat(recoveries(anchors + inside.copy(isValid = false))).isEmpty()
        assertThat(recoveries(anchors + inside.copy(sourceSensor = SourceSensor.UNKNOWN))).isEmpty()
        assertThat(recoveries(anchors + anchors.first().copy(id = 1001L))).isEmpty()
        assertThat(recoveries(anchors + anchors.last().copy(id = 1002L))).isEmpty()
        assertThat(recoveries(listOf(anchors.first().copy(dateCreated = 9999L), anchors.last()))).isEmpty()
        assertThat(recoveries(listOf(anchors.first(), anchors.last().copy(isValid = false)))).isEmpty()
        assertThat(recoveries(anchors.drop(1))).isEmpty()
        assertThat(recoveries()).hasSize(405)

        val smaller = HistoryArchive.plan(nativeRows, points)
        assertThat(smaller.gaps).hasSize(2)
        assertThat(smaller.accepted).isEqualTo(404)
        assertThat(HistoryArchive.save(context(), smaller)).isEqualTo(0)
        assertThat(recoveries(nativeRows)).hasSize(404)
        assertThat(review(nativeRows).count { it.timestamp == inside.timestamp }).isEqualTo(1)
    }

    @Test
    fun rejectedReplacementLeavesOriginalBytesAndReadingsIntact() {
        HistoryArchive.save(context(), HistoryArchive.plan(anchors, points))
        val file = folder.root.listFiles()!!.single()
        val original = file.readBytes()
        val replacement = points.toMutableList()
        replacement[305] = replacement[305].copy(value = 130.0)
        val attempt = runCatching { HistoryArchive.save(context(), HistoryArchive.plan(anchors, replacement)) }
        assertThat(attempt.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
        assertThat(file.readBytes()).isEqualTo(original)
        assertThat(recoveries().map { it.value }).containsExactlyElementsIn(points.subList(1,406).map { it.value }).inOrder()
    }
}
