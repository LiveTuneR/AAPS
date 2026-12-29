package app.aaps.pump.apex

import app.aaps.core.interfaces.notifications.NotificationHandle
import app.aaps.pump.apex.connectivity.commands.pump.Alarm

/** Separate cards per severity, each owned by the service that posted it. */
internal class ApexAlarmCards(
    private val post: (urgent: Boolean, codes: List<Int>) -> NotificationHandle,
    private val dismiss: (NotificationHandle) -> Unit
) {
    private data class Card(val codes: List<Int>, val handle: NotificationHandle)
    private val cards = mutableMapOf<Boolean, Card>()

    @Synchronized
    fun update(codes: List<Int>): List<Int> {
        val active = codes.filter { it != 0 && it != Alarm.NoError.raw }.distinct().sorted()
        val added = active - cards.values.flatMap { it.codes }.toSet()
        for (urgent in listOf(true, false)) {
            val current = active.filter { isUrgent(it) == urgent }
            val previous = cards[urgent]
            if (current == previous?.codes.orEmpty()) continue
            if (current.isEmpty()) {
                cards.remove(urgent)?.let { dismiss(it.handle) }
            } else {
                val next = Card(current, post(urgent, current))
                cards[urgent] = next
                // Ordinary AAPS notifications reuse the ordinal as their handle. Dismissing that
                // handle after replacement would remove the new alarm and silence it immediately.
                if (previous != null && previous.handle != next.handle) dismiss(previous.handle)
            }
        }
        return added
    }

    companion object {
        fun isUrgent(raw: Int): Boolean = when (raw) {
            Alarm.LowBattery.raw, Alarm.LowReservoir.raw, Alarm.CheckGlucose.raw -> false
            else -> true
        }
    }
}
