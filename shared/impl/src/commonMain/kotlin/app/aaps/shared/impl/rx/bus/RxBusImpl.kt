package app.aaps.shared.impl.rx.bus

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.Event
import app.aaps.core.interfaces.rx.events.EventMobileToWear
import app.aaps.core.interfaces.rx.events.EventMobileToWearWatchface
import app.aaps.core.interfaces.rx.events.EventUpdateOverviewCalcProgress
import app.aaps.core.interfaces.rx.weardata.EventData
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlin.reflect.KClass

class RxBusImpl(
    val aapsLogger: AAPSLogger
) : RxBus {

    private val flowPublisher = MutableSharedFlow<Event>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    override fun send(event: Event) {
        if (event !is EventUpdateOverviewCalcProgress)
            aapsLogger.debug(LTag.EVENTS, "Sending ${event.logSummary()}")
        flowPublisher.tryEmit(event)
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : Event> toFlow(eventType: KClass<T>): Flow<T> =
        flowPublisher
            .filter { eventType.isInstance(it) }
            .map { it as T }
}

// Building the log string used to walk the entire glucose graph even with event logging off.
internal fun Event.logSummary(): String = when (this) {
    is EventMobileToWear -> "MobileToWear(${payload.logSummary()})"
    is EventMobileToWearWatchface -> "WatchFace(bytes=${payload.size})"
    is EventData.GraphData -> "GraphData(points=${entries.size})"
    is EventData.TreatmentData -> "TreatmentData(points=${predictions.size}, boluses=${boluses.size})"
    is EventData -> this::class.simpleName ?: "WearEvent"
    else -> toString()
}
