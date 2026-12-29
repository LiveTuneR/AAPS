package app.aaps.plugins.source.aidexble

import app.aaps.core.data.model.GV
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import tk.glucodata.drivers.aidex.native.protocol.AiDexCommandBuilder
import tk.glucodata.drivers.aidex.native.protocol.AiDexKeyExchange
import tk.glucodata.drivers.aidex.native.protocol.AiDexOpcodes
import tk.glucodata.drivers.aidex.native.protocol.AiDexParser
import tk.glucodata.drivers.aidex.native.crypto.Crc16CcittFalse

/** Narrow client for the published GlucoDroid driver. Only normal user pairing,
 * streaming and history reads are exposed. A failed pairing ends this connection. */
internal interface SensorProtocol {
    suspend fun pair(link: AiDexLink)
    fun event(bytes: ByteArray): ByteArray?
    fun infoRequest(): ByteArray
    fun rangeRequest(): ByteArray
    fun pageRequest(offset: Int): ByteArray
    fun close()
}

internal class GlucoDroidClient(serial: String) : SensorProtocol {
    private val session = AiDexKeyExchange(serial)
    private val commands = AiDexCommandBuilder(session)

    override suspend fun pair(link: AiDexLink) {
        link.enable(DATA_PORT)
        link.enable(CONTROL_PORT)
        link.enable(PAIR_PORT)
        val hello = session.getChallenge()
        link.write(PAIR_PORT, hello)
        withTimeout(25_000L) {
            while (true) {
                val reply = link.receive()
                if (reply.port != PAIR_PORT || AiDexParser.isHandshakeEcho(hello, reply.bytes)) continue
                if (reply.bytes.size != 16) throw SensorUnavailable(AiDexState.BOND)
                session.onPairKeyReceived(reply.bytes)
                break
            }
        }
        if (!session.decryptBond(link.read(CONTROL_PORT))) throw SensorUnavailable(AiDexState.BOND)
        link.write(PAIR_PORT, session.getPostBondConfig() ?: throw SensorUnavailable(AiDexState.BOND))
        delay(400L)
        // Android can establish a system bond during setup. Restore only the two subscriptions.
        link.enable(DATA_PORT)
        link.enable(CONTROL_PORT)
    }

    override fun event(bytes: ByteArray) = session.decrypt(bytes)
    override fun infoRequest() = checkNotNull(commands.getStartupDeviceInfo())
    override fun rangeRequest() = checkNotNull(commands.getHistoryRange())
    override fun pageRequest(offset: Int) = checkNotNull(commands.getHistoriesRaw(offset))
    override fun close() = session.reset()
}

internal enum class AiDexState {
    OFF, SEARCHING, CONNECTING, PAIRING, WAITING, LIVE, HISTORY, NO_SIGNAL,
    BOND, SESSION, EXPIRED, PERMISSION, RADIO_OFF, MULTIPLE, UNSUPPORTED, STORAGE, CONFLICT
}

internal data class AiDexViewState(
    val state: AiDexState = AiDexState.OFF,
    val lastSample: Long = 0L,
    val recovered: Int = 0,
    val historyIncomplete: Boolean = false
)

/** All state is connection-local. No estimated start, glucose substitution or transmitter setup. */
internal class AiDexSession(
    private val link: AiDexLink,
    private val protocol: SensorProtocol,
    private val clock: () -> Long,
    private val elapsed: () -> Long,
    private val store: suspend (List<GV>, Boolean) -> Unit,
    private val publish: (AiDexViewState) -> Unit,
    private val resume: (Long) -> Int,
    private val checkpoint: (Long, Int) -> Unit
) {
    suspend fun run() {
        try {
            publish(AiDexViewState(AiDexState.PAIRING))
            withTimeout(70_000L) { protocol.pair(link) }
            val start = sessionStart(link.read(SESSION_TIME), clock()) ?: throw SensorUnavailable(AiDexState.SESSION)
            val expires = readEndTime(start)
            if (clock() >= expires) throw SensorUnavailable(AiDexState.EXPIRED)
            val timeline = AiDexTimeline(start, clock, store)
            publish(AiDexViewState(AiDexState.WAITING))
            stream(timeline, expires)
        } finally {
            try { protocol.close() } finally { link.close() }
        }
    }

    // A normal read of the transmitter's current session, never an activation or clock write.
    private suspend fun readEndTime(start: Long): Long {
        link.write(CONTROL_PORT, protocol.infoRequest())
        val info = withTimeout(20_000L) {
            var result: AiDexParser.StartupDeviceInfo? = null
            while (result == null) {
                val event = link.receive()
                if (event.port != CONTROL_PORT) continue
                val data = protocol.event(event.bytes) ?: continue
                if (data.firstOrNull()?.toInt() != AiDexOpcodes.GET_STARTUP_DEVICE_INFO) continue
                if (!Crc16CcittFalse.validateResponse(data)) throw SensorUnavailable(AiDexState.UNSUPPORTED)
                result = AiDexParser.parseStartupDeviceInfoFrame(data, data.size - 2)
                    ?: throw SensorUnavailable(AiDexState.UNSUPPORTED)
            }
            result
        }
        if (info.wearDays !in 1..254) throw SensorUnavailable(AiDexState.SESSION)
        return start + info.wearDays * 86_400_000L
    }

    private suspend fun stream(timeline: AiDexTimeline, expires: Long) {
        var deadline = elapsed() + MAX_AGE_MS
        var waitingRange = false
        var requested = -1
        var end = -1
        var attempted = false
        var incomplete = false
        var replyDue = 0L
        fun status() {
            val current = timeline.lastLive ?: return
            val state = if (waitingRange || requested >= 0) AiDexState.HISTORY else AiDexState.LIVE
            publish(AiDexViewState(state, timeline.startMs + current.minute * MINUTE_MS, timeline.recovered, incomplete))
        }
        suspend fun requestPage(offset: Int) {
            requested = offset
            link.write(CONTROL_PORT, protocol.pageRequest(offset))
            replyDue = elapsed() + 20_000L
        }
        while (true) {
            val remaining = deadline - elapsed()
            if (remaining <= 0L) throw SensorUnavailable(AiDexState.NO_SIGNAL)
            val msg = withTimeout(remaining) { link.receive() }
            if (clock() >= expires) throw SensorUnavailable(AiDexState.EXPIRED)
            if ((waitingRange || requested >= 0) && elapsed() > replyDue) {
                waitingRange = false
                requested = -1
                incomplete = true
                status()
            }
            when (msg.port) {
                DATA_PORT -> {
                    if (msg.bytes.size != AiDexOpcodes.DATA_FRAME_LENGTH) continue
                    val point = protocol.event(msg.bytes)?.let(::livePoint) ?: continue
                    if (!timeline.live(point)) continue
                    deadline = elapsed() + MAX_AGE_MS - (clock() - point.value(timeline.startMs).timestamp).coerceAtLeast(0L)
                    status()
                    if (!attempted) {
                        attempted = true
                        waitingRange = true
                        link.write(CONTROL_PORT, protocol.rangeRequest())
                        replyDue = elapsed() + 20_000L
                    }
                }
                CONTROL_PORT -> {
                    if (!waitingRange && requested < 0) continue
                    val data = protocol.event(msg.bytes) ?: continue
                    when (data.firstOrNull()?.toInt()) {
                        AiDexOpcodes.GET_HISTORY_RANGE -> {
                            if (!waitingRange) continue
                            val live = timeline.lastLive ?: continue
                            val range = historyBounds(data, live.minute, resume(timeline.startMs)) ?: continue
                            waitingRange = false
                            if (!range.isEmpty()) {
                                end = range.last
                                requestPage(range.first)
                            }
                            status()
                        }
                        AiDexOpcodes.GET_HISTORIES_RAW -> {
                            if (requested < 0) continue
                            val page = historyPage(data, requested, end) ?: continue
                            if (!timeline.page(page, requested, end)) continue
                            checkpoint(timeline.startMs, timeline.through)
                            if (page.next <= end) {
                                delay(180L)
                                requestPage(page.next)
                            } else requested = -1
                            status()
                        }
                    }
                }
            }
        }
    }
}
