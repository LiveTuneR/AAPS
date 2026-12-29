package app.aaps.implementation.receivers

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.SupplicantState
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Suppress("DEPRECATION")
internal class NetworkStatusReaderTest : TestBaseWithProfile() {
    private val cm = mock<ConnectivityManager>()
    private val wifi = mock<WifiManager>()
    private val info = mock<WifiInfo>()

    @BeforeEach fun prepareSnapshot() {
        whenever(context.applicationContext).thenReturn(context)
        whenever(context.getSystemService(Context.CONNECTIVITY_SERVICE)).thenReturn(cm)
        whenever(context.getSystemService(Context.WIFI_SERVICE)).thenReturn(wifi)
        whenever(wifi.connectionInfo).thenReturn(info)
        whenever(info.supplicantState).thenReturn(SupplicantState.COMPLETED)
        whenever(info.ssid).thenReturn("\"home\"")
    }

    private fun network(type: Int): Network {
        val n = mock<Network>()
        val c = mock<NetworkCapabilities>()
        whenever(cm.getNetworkCapabilities(n)).thenReturn(c)
        whenever(c.hasTransport(type)).thenReturn(true)
        if (type == NetworkCapabilities.TRANSPORT_CELLULAR) {
            whenever(c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)).thenReturn(true)
            whenever(c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)).thenReturn(true)
        }
        return n
    }

    @Test fun aVpnDoesNotMarkCellularAsRoamingAndWifiIsReadOnceForAllTransports() {
        val networks = arrayOf(network(NetworkCapabilities.TRANSPORT_WIFI), network(NetworkCapabilities.TRANSPORT_CELLULAR),
            network(NetworkCapabilities.TRANSPORT_VPN))
        whenever(cm.allNetworks).thenReturn(networks, networks.reversedArray())
        val result = checkNotNull(readNetworkStatus(context))
        assertThat(result).isEqualTo(readNetworkStatus(context))
        assertThat(result.ssid).isEqualTo("home")
        assertThat(result.mobileConnected && result.wifiConnected && result.vpnConnected).isTrue()
        assertThat(result.roaming || result.metered).isFalse()
        verify(wifi, times(2)).connectionInfo
    }

    @Test fun ethernetDoesNotInheritAnUnrelatedWifiName() {
        val wired = network(NetworkCapabilities.TRANSPORT_ETHERNET)
        whenever(cm.allNetworks).thenReturn(arrayOf(wired))
        val result = checkNotNull(readNetworkStatus(context))
        assertThat(result.wifiConnected).isTrue()
        assertThat(result.hasKnownSsid).isFalse()
        verify(wifi, never()).connectionInfo
    }

    @Test fun deniedOrRedactedNameCannotEnableThePlatformExemption() {
        val n = network(NetworkCapabilities.TRANSPORT_WIFI)
        whenever(cm.allNetworks).thenReturn(arrayOf(n))
        whenever(info.ssid).thenReturn("<unknown ssid>").thenThrow(SecurityException())
        repeat(2) {
            val current = checkNotNull(readNetworkStatus(context))
            assertThat(current.wifiConnected && current.ssidReadable).isTrue()
            assertThat(current.ssid).isEmpty()
            assertThat(current.hasKnownSsid).isFalse()
        }
    }

    @Test fun explicitRefreshWorksWithoutABroadcastAndCoalescesWhileReading() = runBlocking {
        val owner = CoroutineScope(Dispatchers.IO)
        val store = ReceiverStatusStoreImpl(context, owner, aapsLogger)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val n = network(NetworkCapabilities.TRANSPORT_WIFI)
        whenever(cm.allNetworks).thenAnswer {
            started.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            emptyArray<Network>()
        }.thenReturn(arrayOf(n))
        try {
            store.updateNetworkStatus()
            assertThat(started.await(10, TimeUnit.SECONDS)).isTrue()
            repeat(400) { store.updateNetworkStatus() }
            release.countDown()
            val latest = withTimeout(10_000) { store.networkStatusFlow.first { it?.ssid == "home" } }
            assertThat(latest?.wifiConnected).isTrue()
            verify(cm, times(2)).allNetworks
        } finally {
            release.countDown()
            owner.cancel()
        }
    }
}
