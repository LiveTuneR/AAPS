package app.aaps.pump.apex.connectivity.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.apex.interfaces.ApexBluetoothCallback
import app.aaps.pump.apex.utils.keys.ApexStringKey
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Android callbacks and the real serial dispatcher. No physical adapter or pump commands. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@SuppressLint("MissingPermission")
class ApexBLELifecycleTest {
    private val context = mock<Context>()
    private val manager = mock<BluetoothManager>()
    private val adapter = mock<BluetoothAdapter>()
    private val scanner = mock<BluetoothLeScanner>()
    private val device = mock<BluetoothDevice>()
    private val preferences = mock<Preferences>()
    private val callback = mock<ApexBluetoothCallback>()
    private val address = "02:00:00:00:00:08"
    private lateinit var ble: ApexBLE
    private lateinit var worker: ExecutorCoroutineDispatcher

    @Before fun init() {
        whenever(context.checkPermission(any(), any(), any())).thenReturn(PackageManager.PERMISSION_GRANTED)
        whenever(context.getSystemService(BluetoothManager::class.java)).thenReturn(manager)
        whenever(manager.adapter).thenReturn(adapter)
        whenever(adapter.isEnabled).thenReturn(true)
        whenever(adapter.bluetoothLeScanner).thenReturn(scanner)
        whenever(adapter.getRemoteDevice(address)).thenReturn(device)
        whenever(preferences.get(ApexStringKey.SerialNumber)).thenReturn("123")
        whenever(preferences.get(ApexStringKey.BluetoothAddress)).thenReturn("")
        whenever(device.name).thenReturn("APEX123")
        whenever(device.address).thenReturn(address)
        ble = ApexBLE(mock(), preferences, context, mock(), mock())
        ble.setCallback(callback)
        worker = ApexBLE::class.java.getDeclaredField("dispatcher").apply { isAccessible = true }.get(ble) as ExecutorCoroutineDispatcher
    }

    private fun drain() = runBlocking { withContext(worker) { Unit } }

    @After fun close() {
        if (!::worker.isInitialized) return
        val executor = worker.executor as ExecutorService
        ble.shutdown()
        assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue()
    }

    private fun start(generation: Long = 1): ScanCallback {
        ble.connect(generation)
        drain()
        val captor = argumentCaptor<ScanCallback>()
        verify(scanner, atLeastOnce()).startScan(any<List<ScanFilter>>(), any<ScanSettings>(), captor.capture())
        return captor.lastValue
    }

    private fun result(): ScanResult = mock { on { device } doReturn this@ApexBLELifecycleTest.device }

    @Test fun replacementStopsTheOriginalScannerAndIgnoresLateCallbacks() {
        val first = start()
        val replacement = mock<BluetoothLeScanner>()
        whenever(adapter.bluetoothLeScanner).thenReturn(replacement)
        ble.connect(2)
        drain()
        verify(scanner).stopScan(first)
        verify(replacement, never()).stopScan(first)
        first.onScanFailed(4)
        first.onScanResult(1, result())
        drain()
        assertThat(ble.status).isEqualTo(ApexBLE.Status.CONNECTING)
        verifyNoInteractions(callback)
        verify(adapter, never()).getRemoteDevice(any<String>())
        ble.disconnect()
        drain()
        verify(replacement).stopScan(any<ScanCallback>())
        assertThat(ble.status).isEqualTo(ApexBLE.Status.DISCONNECTED)
    }

    @Test fun lostPermissionDuringScanStopsOnlyOnceAndDoesNotSaveTheAddress() {
        val first = start()
        whenever(device.name).thenThrow(SecurityException())
        first.onScanResult(1, result())
        first.onScanFailed(7)
        drain()
        verify(scanner).stopScan(first)
        verify(callback).onDisconnect(1L)
        verify(preferences, never()).put(eq(ApexStringKey.BluetoothAddress), any())
        assertThat(ble.status).isEqualTo(ApexBLE.Status.DISCONNECTED)
    }

    @Test fun changingTheSerialInvalidatesThePendingSearch() {
        val first = start()
        whenever(preferences.get(ApexStringKey.SerialNumber)).thenReturn("456")
        whenever(device.name).thenReturn("APEX456")
        first.onScanResult(1, result())
        drain()
        verify(callback).onDisconnect(1L)
        verify(preferences, never()).put(eq(ApexStringKey.BluetoothAddress), any())
        verify(adapter, never()).getRemoteDevice(any<String>())
    }

    @Test fun connectionPermissionDoesNotEraseKnownDevice() {
        whenever(preferences.get(ApexStringKey.BluetoothAddress)).thenReturn(address)
        whenever(device.connectGatt(eq(context), eq(false), any(), any())).thenThrow(SecurityException())
        ble.connect(3)
        drain()
        verify(callback).onDisconnect(3L)
        verify(preferences, never()).put(eq(ApexStringKey.BluetoothAddress), any())
        verifyNoInteractions(scanner)
    }

    @Test fun stackDisabledDuringDiscoveryReleasesGattAndLateCallbackCannotReconnect() {
        whenever(preferences.get(ApexStringKey.BluetoothAddress)).thenReturn(address)
        val gatt = mock<BluetoothGatt>()
        val callbacks = argumentCaptor<BluetoothGattCallback>()
        whenever(device.connectGatt(eq(context), eq(false), callbacks.capture(), any())).thenReturn(gatt)
        whenever(gatt.discoverServices()).thenThrow(IllegalStateException())
        ble.connect(4)
        drain()
        callbacks.firstValue.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothGatt.STATE_CONNECTED)
        callbacks.firstValue.onServicesDiscovered(gatt, BluetoothGatt.GATT_SUCCESS)
        drain()
        verify(gatt).close()
        verify(gatt, never()).requestMtu(any())
        verify(callback).onDisconnect(4L)
        verify(callback, never()).onConnect(any())
    }

    @Test fun scannerLookupFailureAndPartialRegistrationCannotLeaveSearchRunning() {
        whenever(adapter.bluetoothLeScanner).thenThrow(SecurityException()).thenReturn(scanner)
        ble.connect(5)
        drain()
        verify(callback).onDisconnect(5L)
        doThrow(IllegalStateException()).whenever(scanner).startScan(any<List<ScanFilter>>(), any<ScanSettings>(), any<ScanCallback>())
        val failed = start(6)
        verify(scanner).stopScan(failed)
        failed.onScanFailed(1)
        drain()
        verify(callback).onDisconnect(6L)
        assertThat(ble.status).isEqualTo(ApexBLE.Status.DISCONNECTED)
    }
}
