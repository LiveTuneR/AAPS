package app.aaps.implementation.receivers

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager
import app.aaps.core.interfaces.receivers.ReceiverStatusStore
import app.aaps.core.interfaces.receivers.ReceiverStatusStore.NetworkStatus
import app.aaps.core.objects.workflow.MetroBroadcastReceiver
import dev.zacsweers.metro.Inject

class NetworkChangeReceiver : MetroBroadcastReceiver() {

    @Inject lateinit var receiverStatusStore: ReceiverStatusStore

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        receiverStatusStore.updateNetworkStatus()
    }
}

/** Snapshot on a network event or an explicit refresh. No periodic scan or new permissions. */
@Suppress("DEPRECATION")
internal fun readNetworkStatus(context: Context): NetworkStatus? {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
    var wifi = false
    var ethernet = false
    var cellular = false
    var vpn = false
    var roaming = false
    var metered = false
    for (network in cm.allNetworks) {
        val caps = cm.getNetworkCapabilities(network) ?: continue
        wifi = wifi || caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        ethernet = ethernet || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        vpn = vpn || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        // A later VPN or Ethernet entry does not describe the cellular plan.
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            cellular = true
            roaming = roaming || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
            metered = metered || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }
    }
    val name = if (wifi) try {
        val manager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        manager?.connectionInfo?.takeIf { it.supplicantState == SupplicantState.COMPLETED }
            ?.ssid?.removeSurrounding("\"")?.takeUnless { it.equals(WifiManager.UNKNOWN_SSID, ignoreCase = true) }
    } catch (_: SecurityException) {
        // A missing name is neither a disconnection nor permission to ignore an allow-list.
        null
    } else null
    return NetworkStatus(cellular, wifi || ethernet, vpn, name.orEmpty(), roaming, metered)
}
