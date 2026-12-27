package app.aaps.ui.compose.stats

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/** Synthetic values only. The synthetic interval spans 406 minutes. */
internal class HistoryArchiveTest {
    private val first = Instant.parse("2020-03-01T04:00:00Z").toEpochMilli()
    private val last = Instant.parse("2020-03-01T10:46:00Z").toEpochMilli()
    private val minute = 60_000L
    private val token = "b99fa242-6c8c-42d2-8f99-58bde7e00041"

    private fun sample(index: Int) = LumiPoint(first + index * minute, 110.25 + (index % 17))
    private fun reading(index: Int): GV {
        val p = sample(index)
        return GV(
            id = index + 10L, dateCreated = p.time + 14_000L, timestamp = p.time, raw = null,
            value = p.value, trendArrow = TrendArrow.NONE, noise = null, sourceSensor = SourceSensor.AIDEX
        )
    }

    private val received = (0..406).map(::sample)
    private val edges = listOf(reading(0), reading(406))
    private val times = received.map { it.time }.toLongArray()
    private val values = received.map { it.value }.toDoubleArray()

    private fun invalid(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    @Test
    fun plans405OriginalMinutesStrictlyInsideVerifiedAnchors() {
        val start = first - minute
        val end = last + minute
        val request = LumiRequest(start, end, token)
        val rows = request.accept(1, start, end, token, times, values, end + 5 * minute)
        val plan = HistoryArchive.plan(edges.reversed(), rows)
        assertEquals(407, plan.received)
        assertEquals(2, plan.matched)
        assertEquals(0, plan.conflicts)
        assertEquals(405, plan.accepted)
        val gap = plan.gaps.single()
        assertEquals(405, gap.minutesMissing)
        assertEquals(first, gap.before.timestamp)
        assertEquals(last, gap.after.timestamp)
        assertEquals(Instant.parse("2020-03-01T04:01:00Z").toEpochMilli(), gap.points.first().time)
        assertEquals(Instant.parse("2020-03-01T10:45:00Z").toEpochMilli(), gap.points.last().time)
        assertEquals(received.subList(1, 406), gap.points)
        assertEquals(plan, HistoryArchive.plan(edges, rows))
        assertEquals(0, HistoryArchive.plan((0..406).map(::reading), rows).accepted)
    }

    @Test
    fun retainsPartialRowsAndNeverInterpolates() {
        val partial = received.filterIndexed { i, _ -> i !in 100..109 }
        val gap = HistoryArchive.plan(edges, partial).gaps.single()
        assertEquals(405, gap.minutesMissing)
        assertEquals(395, gap.points.size)
        assertTrue(gap.points.none { it.time in sample(100).time..sample(109).time })
        assertEquals(0, HistoryArchive.plan(edges, listOf(sample(0), sample(406))).accepted)
        assertEquals(0, HistoryArchive.plan(edges, received.drop(1)).accepted)
        assertEquals(0, HistoryArchive.plan(edges, received.dropLast(1)).accepted)
    }

    @Test
    fun invalidatedOverwrittenOrForeignNativeRowsBlockRecovery() {
        val mid = reading(200)
        for (barrier in listOf(
            mid.copy(isValid = false), mid.copy(referenceId = 9L), mid.copy(id = -1),
            mid.copy(sourceSensor = SourceSensor.UNKNOWN), mid.copy(sourceSensor = SourceSensor.AIDEX_X),
            mid.copy(value = mid.value + 1), mid.copy(timestamp = mid.timestamp + 1001L)
        )) {
            val plan = HistoryArchive.plan(edges + barrier, received)
            assertEquals(0, plan.accepted)
            assertEquals(1, plan.conflicts)
        }
        val duplicate = HistoryArchive.plan(edges + mid + mid.copy(id = 1234L), received)
        assertEquals(0, duplicate.accepted)
        assertEquals(1, duplicate.conflicts)
        val occupied = HistoryArchive.plan(edges + mid, received)
        assertEquals(404, occupied.accepted)
        assertEquals(2, occupied.gaps.size)
        assertTrue(occupied.gaps.flatMap { it.points }.none { it.time == mid.timestamp })
    }

    @Test
    fun requiresTwoReliableAnchorsAndRefusesLongCrossDayBridge() {
        assertTrue(HistoryArchive.plan(emptyList(), received).gaps.isEmpty())
        assertTrue(HistoryArchive.plan(edges.take(1), received).gaps.isEmpty())
        assertEquals(0, HistoryArchive.plan(edges + reading(0), received).accepted)
        val wrongValue = reading(406).copy(value = reading(406).value - 0.6)
        assertEquals(0, HistoryArchive.plan(listOf(edges.first(), wrongValue), received).accepted)
        val tooLong = listOf(sample(0), sample(3), sample(1441))
        assertEquals(0, HistoryArchive.plan(listOf(reading(0), reading(1441)), tooLong).accepted)
    }

    @Test
    fun invalidIntervalUnorderedDuplicateAndMalformedRowsFailClosed() {
        fun checkInvalid(ts: LongArray, v: DoubleArray = DoubleArray(ts.size) { 115.0 }) =
            invalid { HistoryArchive.validate(first, last + minute, ts, v) }
        checkInvalid(longArrayOf())
        checkInvalid(longArrayOf(first), doubleArrayOf())
        checkInvalid(longArrayOf(first - 1))
        checkInvalid(longArrayOf(last + minute))
        checkInvalid(longArrayOf(first, first))
        checkInvalid(longArrayOf(first, first), doubleArrayOf(120.0, 130.0))
        checkInvalid(longArrayOf(first, first + 59_999L))
        checkInvalid(longArrayOf(last, first))
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1.0, 0.0, 1800.01)) {
            checkInvalid(longArrayOf(first), doubleArrayOf(bad))
        }
        invalid { HistoryArchive.validate(0, last + minute, times, values) }
        invalid { HistoryArchive.validate(first, first, times, values) }
        invalid { HistoryArchive.validate(first, first + HistoryArchive.WEEK + 1, times, values) }
        val excessive = LongArray(HistoryArchive.LIMIT + 1) { first + it * minute }
        invalid { HistoryArchive.validate(first, first + HistoryArchive.WEEK, excessive, DoubleArray(excessive.size) { 100.0 }) }
        assertEquals(received, HistoryArchive.validate(first, last + 1, times, values))
    }

    @Test
    fun rejectsMismatchedOrExpiredResponseAndEmptyNonce() {
        val until = last + minute
        val req = LumiRequest(first, until, token)
        val now = until + 5 * minute
        invalid { req.accept(2, first, until, token, times, values, now) }
        invalid { req.accept(1, first + 1, until, token, times, values, now) }
        invalid { req.accept(1, first, until + 1, token, times, values, now) }
        invalid { req.accept(1, first, until, "other", times, values, now) }
        invalid { req.accept(1, first, until, null, times, values, now) }
        invalid { LumiRequest(first, until, "").accept(1, first, until, "", times, values, now) }
        invalid { req.accept(1, first, until, token, times, values, until - 1) }
        invalid { req.accept(1, first, until, token, times, values, until + 30 * minute + 1) }
    }

    @Test
    fun nearDuplicateAcrossMinuteBoundaryDoesNotCreateAnotherReading() {
        val edge = first + minute
        for (start in listOf(edge - 500L, edge + 500L)) {
            invalid { HistoryArchive.validate(first, last, longArrayOf(start, start + 1558L), doubleArrayOf(113.0, 112.0)) }
        }
        // Regular clock jitter keeps the original timestamps.
        val times = longArrayOf(edge - 500L, edge + minute - 900L)
        assertEquals(times.toList(), HistoryArchive.validate(first, last, times, doubleArrayOf(111.0, 111.0)).map { it.time })
    }
}
