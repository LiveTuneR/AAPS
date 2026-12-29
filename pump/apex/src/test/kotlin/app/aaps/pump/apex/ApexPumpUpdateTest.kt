package app.aaps.pump.apex

import app.aaps.core.interfaces.notifications.NotificationHandle
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.pump.apex.connectivity.commands.pump.Alarm
import app.aaps.pump.apex.connectivity.commands.pump.BatteryLevel
import app.aaps.pump.apex.connectivity.commands.pump.StatusV1
import com.google.common.truth.Truth.assertThat
import org.joda.time.DateTime
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class ApexPumpUpdateTest {
    @Test fun `other BLE activity cannot mask a silent status feed and only a new read clears the warning`() {
        val shown = mutableListOf<Int>()
        val cleared = mutableListOf<Int>()
        val watch = ApexReadWatch(300_000L,
            { shown.add(shown.size + 1); NotificationHandle(shown.size) }, { cleared.add(it.instanceKey) })
        val busy = ApexCommDirector.DiagnosticSnapshot("Ready", 4, true, 1, null, null, 600_000L, 10L)
        watch.received(4, 1000)
        assertThat(watch.recent(4, 25_999)).isTrue()
        assertThat(watch.recent(4, 26_000)).isFalse()
        assertThat(watch.recent(5, 1_001)).isFalse()
        assertThat(watch.recent(4, 999)).isFalse()
        watch.check(busy, 300_999)
        assertThat(shown).isEmpty()
        repeat(5) { watch.check(busy, 301_000L + it * 30_000L) }
        assertThat(shown).containsExactly(1)
        watch.check(busy.copy(state = "Backoff"), 800_000)
        assertThat(cleared).isEmpty()
        watch.received(5, 900_000)
        assertThat(cleared).containsExactly(1)
        watch.check(busy.copy(generation = 6, stateAgeMs = 2000), 1_800_000)
        watch.check(busy.copy(desiredConnection = false), 1_800_000)
        assertThat(shown).containsExactly(1)
        watch.check(busy.copy(generation = 6), 1_800_000)
        watch.reset()
        assertThat(cleared).containsExactly(1, 2)
    }

    @Test fun `replacing an alarm in the same Android slot does not dismiss the replacement`() {
        val active = mutableMapOf<Int, List<Int>>()
        val cleared = mutableListOf<Int>()
        val alarm = NotificationId.APEX_ACTIVE_ALARM.ordinal
        val warning = NotificationId.APEX_ACTIVE_WARNING.ordinal
        val cards = ApexAlarmCards(
            post = { urgent, codes ->
                val key = if (urgent) alarm else warning
                active[key] = codes
                NotificationHandle(key)
            },
            dismiss = { active.remove(it.instanceKey); cleared.add(it.instanceKey) }
        )
        val first = Alarm.NoDelivery.raw
        val second = Alarm.MotorError.raw
        cards.update(listOf(first, Alarm.LowBattery.raw))
        cards.update(listOf(first, second, Alarm.LowReservoir.raw))
        cards.update(listOf(second, Alarm.LowReservoir.raw))
        assertThat(cleared).isEmpty()
        assertThat(active[alarm]).containsExactly(second)
        assertThat(active[warning]).containsExactly(Alarm.LowReservoir.raw)
        cards.update(listOf(Alarm.LowReservoir.raw))
        assertThat(cleared).containsExactly(alarm)
        assertThat(active.keys).containsExactly(warning)
        cards.update(emptyList())
        assertThat(active).isEmpty()
        assertThat(cleared).containsExactly(alarm, warning)
    }

    @Test fun `alarms change independently and only the handles owned by this pump are cleared`() {
        val posted = mutableListOf<Pair<Boolean, List<Int>>>()
        val cleared = mutableListOf<Int>()
        val cards = ApexAlarmCards(
            post = { urgent, codes -> posted.add(urgent to codes); NotificationHandle(posted.size) },
            dismiss = { cleared.add(it.instanceKey) }
        )
        val warning = Alarm.LowBattery.raw
        val urgent = Alarm.NoDelivery.raw
        assertThat(cards.update(listOf(warning, warning))).containsExactly(warning)
        assertThat(cards.update(listOf(warning, urgent))).containsExactly(urgent)
        assertThat(cards.update(listOf(urgent, warning))).isEmpty()
        assertThat(posted).containsExactly(false to listOf(warning), true to listOf(urgent))
        assertThat(cleared).isEmpty()
        assertThat(cards.update(listOf(warning, urgent, 0x7f01))).containsExactly(0x7f01)
        assertThat(posted.last()).isEqualTo(true to listOf(urgent, 0x7f01))
        assertThat(cleared).containsExactly(2)
        cards.update(listOf(warning))
        assertThat(cleared).containsExactly(2, 3)
        cards.update(listOf(0, Alarm.NoError.raw))
        cards.update(emptyList())
        assertThat(cleared).containsExactly(2, 3, 1)
        assertThat(cards.update(listOf(warning))).containsExactly(warning)
    }

    @Test fun `a temporary basal crossing midnight uses minutes and the pump sample time`() {
        val at = DateTime.parse("2026-12-24T00:03:00Z").millis
        val temp = ApexPump.TBR(0.0, null, true, 30, 10)
        assertThat(temp.startedAt(at)).isEqualTo(DateTime.parse("2026-12-23T23:53:00Z").millis)
        assertThat(temp.remainingMinutes).isEqualTo(20)
        assertThat(temp.endsAt(at)).isEqualTo(DateTime.parse("2026-12-24T00:23:00Z").millis)
        assertThat(temp.copy(elapsedMinutes = 31).remainingMinutes).isEqualTo(0)
    }

    @Test fun `a simultaneous change in basal and reservoir does not hide a new alarm`() {
        val pump = ApexPump(mock())
        val sample = mock<StatusV1>()
        whenever(sample.batteryLevel).thenReturn(BatteryLevel.High)
        whenever(sample.dateTime).thenReturn(DateTime(1_700_000_000_000L))
        whenever(sample.currentBasalRate).thenReturn(20)
        whenever(sample.reservoir).thenReturn(70_000)
        whenever(sample.alarms).thenReturn(listOf(Alarm.LowBattery))
        val first = pump.updateFromV1(sample)
        assertThat(first.changes).containsAtLeast(ApexPump.Update.AlarmsChanged, ApexPump.Update.ReservoirChanged, ApexPump.Update.BasalChanged)
        assertThat(pump.updateFromV1(sample).changes).isEmpty()
        whenever(sample.currentBasalRate).thenReturn(22)
        whenever(sample.reservoir).thenReturn(69_000)
        whenever(sample.alarms).thenReturn(listOf(Alarm.LowBattery, Alarm.NoDelivery))
        val next = pump.updateFromV1(sample)
        assertThat(next.changes).containsAtLeast(ApexPump.Update.AlarmsChanged, ApexPump.Update.ReservoirChanged, ApexPump.Update.BasalChanged)
        assertThat(next.previous?.alarms).containsExactly(Alarm.LowBattery)
    }
}
