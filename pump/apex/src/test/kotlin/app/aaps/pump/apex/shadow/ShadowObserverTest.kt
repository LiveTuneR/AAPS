package app.aaps.pump.apex.shadow

import app.aaps.pump.apex.connectivity.commands.pump.PumpObjectModel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.joda.time.DateTimeZone
import org.joda.time.LocalDate
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File

class ShadowObserverTest {
    private val t = LocalDate(2026, 12, 26).toDateTimeAtStartOfDay(DateTimeZone.UTC).millis + 3_600_000L
    private val start = Steps(400, 20, 40)
    private var live = true
    private var idle = true
    private var supported = true
    private var requests = 0
    private var reads = 0
    private val observer = ShadowObserver()
    private val rows = mutableListOf<Observation>()
    private var totals = ShadowStatus()
    private var history: LocalReading = LocalReading.Units(.04, .01, 0.0, 1.0)

    @Test fun combinedExportReadsOnlyTheSelectedDaysAndPump(@TempDir root: File) = runTest {
        val journal = ShadowJournal(root, "first")
        val other = ShadowJournal(root, "second")
        take(0, save = journal::append)
        take(10, save = journal::append)
        val end = t + 11 * MINUTE_MS
        assertThat(other.snapshot(t, end)).isNull()
        val all = journal.snapshot(t, end)!!
        assertThat(all.trimEnd().lines()).hasSize(3)
        assertThat(all).doesNotContain("first")
        val recent = journal.snapshot(t + MINUTE_MS, end)!!
        assertThat(recent.trimEnd().lines()).hasSize(2)
        assertThat(recent).doesNotContain("BASELINE")
        assertThat(journal.snapshot(t, t + 900)).isNull()
    }

    private fun pulse(min: Int, steps: Steps = start): Pulse {
        val ms = min * MINUTE_MS
        return Pulse(t + ms + 1000, ms, 1, 12, DateTimeZone.UTC, t + ms, steps.total, false)
    }

    private suspend fun take(
        min: Int, steps: Steps = start, at: Pulse = pulse(min, steps),
        save: (Observation) -> Unit = { rows.add(it) },
        reply: suspend () -> List<PumpObjectModel>? = { listOf(ShadowFrame(shadowWire(steps = steps))) }
    ) {
        observer.observe(at, supported, { live }, { idle }, { requests++; reply() },
            { _, _ -> reads++; history }, save, { totals = it })
    }

    @Test fun noRequestsWhenOffBusyOrUnsupportedAndNoLateWriteAfterOptOut() = runTest {
        live = false
        take(0)
        live = true
        supported = false
        take(2)
        assertThat(totals.last?.verdict).isEqualTo(Verdict.UNSUPPORTED)
        supported = true
        idle = false
        take(4)
        assertThat(requests).isEqualTo(0)
        assertThat(rows.single().verdict).isEqualTo(Verdict.BUSY)
        idle = true
        take(6) { live = false; listOf(ShadowFrame(shadowWire())) }
        assertThat(requests).isEqualTo(1)
        assertThat(rows).hasSize(1)
        assertThat(reads).isEqualTo(0)
    }

    @Test fun overlappingAndTooFrequentHeartbeatsDoNotAddTraffic() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val first = async { take(0) { started.complete(Unit); finish.await(); listOf(ShadowFrame(shadowWire())) } }
        started.await()
        take(2)
        finish.complete(Unit)
        first.await()
        take(1)
        assertThat(requests).isEqualTo(1)
        assertThat(rows.single().verdict).isEqualTo(Verdict.BASELINE)
    }

    @Test fun threeLostRepliesBackOffUntilAnExistingHeartbeatThirtyMinutesLater() = runTest {
        for (min in 0..32 step 2) take(min) { null }
        assertThat(requests).isEqualTo(3)
        assertThat(reads).isEqualTo(0)
        take(34)
        take(36)
        assertThat(requests).isEqualTo(5)
        assertThat(totals.intervals).isEqualTo(1)
    }

    @Test fun bolusDisagreementIsVisibleButRecoveryCountsTheSpanOnlyOnce() = runTest {
        take(0)
        take(2, Steps(402, 20, 60))
        assertThat(totals.intervals).isEqualTo(0)
        assertThat(rows.last().verdict).isEqualTo(Verdict.BOLUS_PENDING)
        assertThat(rows.last().bolusDelta).isEqualTo(.5)
        history = LocalReading.Units(.08, .02, .5, 1.0)
        take(4, Steps(403, 22, 60))
        assertThat(rows.last().from).isEqualTo(t)
        assertThat(rows.last().basalDelta!!).isWithin(1e-10).of(.025)
        assertThat(totals.minutes).isEqualTo(4)
        history = LocalReading.Units(.05, 0.0, 0.0, 1.0)
        take(6, Steps(404, 22, 60))
        assertThat(rows.last().from).isEqualTo(t + 4 * MINUTE_MS)
        assertThat(rows.last().basalDelta!!).isWithin(1e-10).of(-.025)
        assertThat(totals.intervals).isEqualTo(2)
        assertThat(totals.minutes).isEqualTo(6)
        assertThat(totals.v4).isWithin(1e-10).of(.15)
        assertThat(totals.aaps).isWithin(1e-10).of(.15)
        assertThat(totals.maxAbs).isWithin(1e-10).of(.025)
        assertThat(totals.deferred).isEqualTo(1)
        assertThat(totals.pendingAttempts).isEqualTo(1)
        assertThat(totals.bolus).isEqualTo(.5)
    }

    @Test fun statusDisagreementIncompleteBurstsAndMissingProfileNeverCountAsZero() = runTest {
        take(0)
        take(2, Steps(402, 20, 40), pulse(2))
        take(4) { listOf(ShadowFrame(shadowWire(0, 2))) }
        history = LocalReading.Missing.PROFILE
        take(6)
        assertThat(reads).isEqualTo(1)
        assertThat(totals.intervals).isEqualTo(0)
        assertThat(rows.map { it.verdict }).containsExactly(
            Verdict.BASELINE, Verdict.STATUS, Verdict.INVALID, Verdict.MISSING_ROWS
        ).inOrder()
        history = LocalReading.Units(.15, .25, 1.0, 2.0)
        take(8, Steps(402, 26, 60))
        assertThat(totals.intervals).isEqualTo(1)
        assertThat(totals.minutes).isEqualTo(8)
        assertThat(totals.v4).isWithin(1e-10).of(.4)
        assertThat(rows.last().bolus).isEqualTo(1.0)
    }

    @Test fun noBridgingAReconnectClockChangeOrLongOutage() = runTest {
        take(0)
        take(2, at = pulse(2).copy(generation = 2))
        take(4, at = pulse(4).copy(generation = 2, elapsed = 260_000))
        take(26, at = pulse(26).copy(generation = 2, elapsed = 26 * MINUTE_MS + 20_000L))
        take(28, at = pulse(28).copy(pumpTime = t))
        take(30)
        assertThat(rows.map { it.verdict }).containsExactly(
            Verdict.BASELINE, Verdict.RESET, Verdict.CLOCK, Verdict.GAP, Verdict.CLOCK, Verdict.BASELINE
        ).inOrder()
        assertThat(reads).isEqualTo(0)
    }

    @Test fun failedStorageIsVisibleAndDoesNotTriggerMoreReads() = runTest {
        take(0, save = { throw java.io.IOException() })
        take(2, Steps(401, 21, 40))
        assertThat(totals.storageError).isTrue()
        assertThat(totals.intervals).isEqualTo(1)
        assertThat(requests).isEqualTo(2)
    }

    @Test fun exportRetainsSevenUtcDatesAndOnlyThisPumpWithNoIdentity(@TempDir dir: File) = runTest {
        take(0)
        take(2, Steps(402, 21, 40))
        val log = ShadowJournal(dir, "pump-private")
        val other = ShadowJournal(dir, "other")
        val first = rows.first()
        val day = 86_400_000L
        for (offset in -8..0) {
            val p = first.pulse.copy(wall = t + offset * day)
            log.append(first.copy(pulse = p))
        }
        other.append(first.copy(verdict = Verdict.UNAVAILABLE))
        log.append(rows.last())
        val out = ByteArrayOutputStream()
        ShadowJournal(dir, "pump-private").export(t + day / 2, out)
        val text = out.toString("UTF-8")
        assertThat(text).doesNotContain("private")
        assertThat(text).doesNotContain("UNAVAILABLE")
        assertThat(text).doesNotContain((t - 7 * day).toString())
        val lines = text.trim().lines()
        assertThat(lines).hasSize(9)
        val fields = lines.first().split(',')
        for (line in lines) assertThat(line.split(',')).hasSize(fields.size)
        val last = fields.zip(lines.last().split(',')).toMap()
        assertThat(last["scheduled_steps"]).isEqualTo("2")
        assertThat(last["temp_steps"]).isEqualTo("1")
        assertThat(last["basal_delta_u"]).isEqualTo("0.025000000")
        assertThat(last["bolus_delta_u"]).isEqualTo("0.000000000")
        assertThat(last["from_ms"]).isEqualTo(t.toString())
        assertThat(dir.walk().filter { it.isFile }.toList()).hasSize(8)
    }
}
