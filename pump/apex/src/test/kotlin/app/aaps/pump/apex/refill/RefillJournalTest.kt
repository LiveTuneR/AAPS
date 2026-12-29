package app.aaps.pump.apex.refill

import app.aaps.core.data.model.TE
import app.aaps.pump.apex.connectivity.commands.device.GetValue
import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import app.aaps.pump.apex.connectivity.commands.pump.PumpObject
import app.aaps.pump.apex.utils.keys.ApexBooleanKey
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.joda.time.DateTime
import org.joda.time.DateTimeZone
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

internal fun refillWire(index: Int, count: Int, kind: Int, parts: List<Int> = listOf(26, 12, 24, 23, 58, 12)): PumpCommand {
    val data = byteArrayOf(0xaa.toByte(), 18, count.toByte(), 0xa3.toByte(), 4, index.toByte(),
        *parts.map { it.toByte() }.toByteArray(), 20, 0, kind.toByte(), 0, 0, 0)
    return PumpCommand(data).also { it.calculatedChecksum().copyInto(data, 16) }
}

class RefillJournalTest {
    private val now = DateTime.parse("2026-12-25T00:01:00Z").millis
    private val reservoir = RefillFrame(refillWire(1, 2, 1))
    private val cannula = RefillFrame(refillWire(0, 2, 0, listOf(26, 12, 25, 0, 0, 0)))
    private fun batch(vararg rows: RefillFrame) = readRefillJournal(rows.toList(), 12, now, DateTimeZone.UTC)

    @Test fun journalIsAnOptionalReadOnlyQuery() {
        val query = GetValue(mock(), GetValue.Value.RefillHistory)
        assertThat(query.type).isEqualTo(0x55)
        assertThat(query.valueId).isEqualTo(4)
        assertThat(query.isWrite).isFalse()
        assertThat(query.value.singleValueReturn).isFalse()
        assertThat(PumpObject.fromDeviceCommand(query)).isEqualTo(PumpObject.RefillEntry)
        assertThat(ApexBooleanKey.RefillJournal.defaultValue).isFalse()
        assertThat(ApexBooleanKey.RefillJournal.exportable).isFalse()
        assertThat(refillWire(0, 1, 0).verify()).isTrue()
    }

    @Test fun fullAnswerKeepsSeparateTimesAcrossMidnightEvenIfFramesArriveReordered() {
        val rows = batch(reservoir, cannula)!!
        assertThat(rows.map { it.type }).containsExactly(TE.Type.CANNULA_CHANGE, TE.Type.INSULIN_CHANGE).inOrder()
        assertThat(rows.first().time).isEqualTo(now - 60_000L)
        assertThat(rows.last().time).isEqualTo(now - 168_000L)
        assertThat(rows.last().steps).isEqualTo(20)
    }

    @Test fun timestampsAreDecodedByProtocolAndAmbiguousTimesDoNotGetInvented() {
        val bcd = RefillFrame(refillWire(0, 1, 1, listOf(0x26, 0x12, 0x24, 0x23, 0x58, 0x12)))
        assertThat(bcd.read(10, DateTimeZone.UTC)).isEqualTo(reservoir.read(12, DateTimeZone.UTC))
        assertThat(bcd.read(9, DateTimeZone.UTC)).isNull()
        assertThat(reservoir.read(11, DateTimeZone.UTC)).isEqualTo(reservoir.read(12, DateTimeZone.UTC))
        val bad = RefillFrame(refillWire(0, 1, 1, listOf(0x26, 0x0a, 0x24, 0x23, 0x58, 0x12)))
        assertThat(bad.read(10, DateTimeZone.UTC)).isNull()
        val berlin = DateTimeZone.forID("Europe/Berlin")
        for (date in listOf(listOf(26, 10, 25, 2, 30, 0), listOf(26, 3, 29, 2, 30, 0), listOf(26, 2, 31, 0, 0, 0))) {
            assertThat(RefillFrame(refillWire(0, 1, 0, date)).read(12, berlin)).isNull()
        }
    }

    @Test fun incompleteMixedUnknownBrokenAndFutureRowsAreNotImported() {
        assertThat(batch()).isNull()
        assertThat(batch(cannula)).isNull()
        assertThat(batch(cannula, cannula)).isNull()
        assertThat(batch(RefillFrame(refillWire(0, 1, 0)), reservoir)).isNull()
        assertThat(batch(RefillFrame(refillWire(0, 1, 8)))).isNull()
        assertThat(batch(RefillFrame(refillWire(0, 1, 1, listOf(26, 0, 24, 2, 0, 0))))).isNull()
        assertThat(batch(RefillFrame(refillWire(0, 1, 1, listOf(26, 12, 25, 2, 0, 0))))).isNull()
        fun short(count: Int) = RefillFrame(PumpCommand(byteArrayOf(0xaa.toByte(), 8, count.toByte(), 0xa3.toByte(), 4, 0, 0, 0)))
        assertThat(batch(short(0))).isEmpty()
        assertThat(batch(short(2))).isNull()
    }

    @Test fun preserveNewerManualRecordAndDoNotDuplicateAnImport() = runTest {
        val last = mutableMapOf(TE.Type.CANNULA_CHANGE to now)
        val inserted = mutableListOf<RefillRecord>()
        repeat(2) {
            assertThat(importRefills(batch(reservoir, cannula)!!, { true }, { last[it] }) {
                last[it.type] = it.time
                inserted += it
                true
            }).isTrue()
        }
        assertThat(inserted.single().type).isEqualTo(TE.Type.INSULIN_CHANGE)
        assertThat(last[TE.Type.CANNULA_CHANGE]).isEqualTo(now)
    }

    @Test fun aSerialSwitchDuringTheDatabaseCheckCannotRecordAChange() = runTest {
        var current = true
        assertThat(importRefills(batch(reservoir, cannula)!!, { current }, { current = false; null }) {
            error("Stale insert")
        }).isFalse()
        assertThat(importRefills(batch(reservoir, cannula)!!, { true }, { null }) { false }).isFalse()
    }

    @Test fun oneReadPerHalfHourAndGrowthRetriesOnlyOnSubsequentHeartbeats() {
        val s = RefillSchedule()
        val t = (now / 1_800_000L) * 1_800_000L
        s.observe("pump", 20.0, 0, t)
        assertThat(s.begin("pump", 0, t)).isTrue()
        assertThat(s.begin("pump", 1, t + 1)).isFalse()
        s.complete("pump", t, null)
        assertThat(s.begin("pump", 120_000L, t + 120_000L)).isFalse()
        s.observe("pump", 26.0, 240_000L, t + 240_000L)
        assertThat(s.begin("pump", 240_000L, t + 240_000L)).isTrue()
        s.complete("pump", t + 240_000L, t - 5000L)
        assertThat(s.begin("pump", 360_000L, t + 360_000L)).isTrue()
        s.complete("pump", t + 360_000L, t + 200_000L)
        assertThat(s.begin("pump", 480_000L, t + 480_000L)).isFalse()
        assertThat(s.begin("pump", 1_800_000L, t + 1_800_000L)).isTrue()
        assertThat(s.begin("pump", 1_920_000L, t + 1_920_000L)).isTrue()
        s.observe("another", 100.0, 1_930_000L, t + 1_930_000L)
        assertThat(s.begin("pump", 1_930_000L, t + 1_930_000L)).isFalse()
        assertThat(s.begin("another", 1_930_000L, t + 1_930_000L)).isTrue()
    }
}
