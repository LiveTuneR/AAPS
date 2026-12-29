package app.aaps.implementation.receivers

import android.content.Context
import app.aaps.core.data.diagnostics.EnergyRuntimeCounters
import app.aaps.core.interfaces.di.ApplicationScope
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.receivers.ReceiverStatusStore
import app.aaps.core.interfaces.receivers.ReceiverStatusStore.ChargingStatus
import app.aaps.core.interfaces.receivers.ReceiverStatusStore.NetworkStatus
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class ReceiverStatusStoreImpl(
    context: Context, @ApplicationScope owner: CoroutineScope, log: AAPSLogger
) : ReceiverStatusStore {

    private val _networkStatusFlow = MutableStateFlow<NetworkStatus?>(null)
    override val networkStatusFlow: StateFlow<NetworkStatus?> = _networkStatusFlow

    override fun setNetworkStatus(event: NetworkStatus) {
        _networkStatusFlow.value = event
    }

    override val isWifiConnected: Boolean
        get() = _networkStatusFlow.value?.wifiConnected == true

    override val isKnownNetworkStatus: Boolean
        get() = _networkStatusFlow.value != null

    override val isConnected: Boolean
        get() = _networkStatusFlow.value?.let { it.wifiConnected || it.mobileConnected } == true

    // The receiver is registered at runtime for system actions. A class-targeted broadcast
    // with no action cannot refresh it. Both paths use one reader and retain the last request
    // during a burst of Wi-Fi, VPN and connectivity events. No worker exists until first use.
    private val refresh by lazy {
        Channel<Unit>(Channel.CONFLATED).also { requests ->
            owner.launch(Dispatchers.IO) {
                for (request in requests) {
                    EnergyRuntimeCounters.add("network.reads")
                    _networkStatusFlow.value = try {
                        readNetworkStatus(context)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        log.error(LTag.CORE, "Network state unavailable: ${error::class.simpleName}")
                        null
                    }
                }
            }
        }
    }

    override fun updateNetworkStatus() {
        EnergyRuntimeCounters.add("network.refreshRequests")
        refresh.trySend(Unit)
    }

    private val _chargingStatusFlow = MutableStateFlow<ChargingStatus?>(null)
    override val chargingStatusFlow: StateFlow<ChargingStatus?> = _chargingStatusFlow

    override fun setChargingStatus(event: ChargingStatus) {
        _chargingStatusFlow.value = event
    }

    override val isCharging: Boolean
        get() = _chargingStatusFlow.value?.isCharging == true

    override val batteryLevel: Int
        get() = _chargingStatusFlow.value?.batteryLevel ?: 0
}
