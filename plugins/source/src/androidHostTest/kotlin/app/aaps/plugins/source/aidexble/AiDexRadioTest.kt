package app.aaps.plugins.source.aidexble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/** No remote device or system Bluetooth API is contacted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@SuppressLint("MissingPermission")
@OptIn(ExperimentalCoroutinesApi::class)
class AiDexRadioTest {
    private val context = mock<Context>()
    private val device = mock<BluetoothDevice>()
    private val gatt = mock<BluetoothGatt>()
    private val radio = AiDexRadio()

    @Test fun noBluetoothPermissionNeverOpensTheTransmitter() = runTest {
        whenever(context.checkSelfPermission(any())).thenReturn(PackageManager.PERMISSION_DENIED)
        val stop = runCatching { radio.open(context, device) }.exceptionOrNull() as SensorUnavailable
        assertThat(stop.problem).isEqualTo(AiDexState.PERMISSION)
        verify(device, never()).connectGatt(any(), eq(false), eq(radio), eq(BluetoothDevice.TRANSPORT_LE))
    }

    @Test fun staleGattCallbacksAreIgnoredAndNotificationBytesAreCopied() = runTest {
        whenever(context.checkSelfPermission(any())).thenReturn(PackageManager.PERMISSION_GRANTED)
        whenever(device.connectGatt(context, false, radio, BluetoothDevice.TRANSPORT_LE)).thenReturn(gatt)
        val service = BluetoothGattService(CGM_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        for (port in listOf(PAIR_PORT, CONTROL_PORT, DATA_PORT, SESSION_TIME)) {
            val c = BluetoothGattCharacteristic(port, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
            c.addDescriptor(BluetoothGattDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"), 0))
            service.addCharacteristic(c)
        }
        whenever(gatt.getService(CGM_SERVICE)).thenReturn(service)
        whenever(gatt.discoverServices()).thenReturn(true)
        whenever(gatt.requestMtu(247)).thenReturn(true)
        val opening = async { radio.open(context, device) }
        runCurrent()
        radio.onConnectionStateChange(gatt, 0, BluetoothProfile.STATE_CONNECTED)
        runCurrent()
        radio.onServicesDiscovered(gatt, 0)
        runCurrent()
        radio.onMtuChanged(gatt, 247, 0)
        opening.await()
        val c = service.getCharacteristic(DATA_PORT)!!
        val desc = c.descriptors.single()
        whenever(gatt.setCharacteristicNotification(c, true)).thenReturn(true)
        whenever(gatt.writeDescriptor(eq(desc), any())).thenReturn(BluetoothStatusCodes.SUCCESS)
        val subscription = async { radio.enable(DATA_PORT) }
        runCurrent()
        val stale = mock<BluetoothGatt>()
        radio.onDescriptorWrite(stale, desc, BluetoothGatt.GATT_FAILURE)
        runCurrent()
        assertThat(subscription.isCompleted).isFalse()
        radio.onDescriptorWrite(gatt, desc, 0)
        subscription.await()
        radio.onCharacteristicChanged(stale, c, byteArrayOf(91))
        val data = byteArrayOf(9,8,7)
        radio.onCharacteristicChanged(gatt, c, data)
        data.fill(0)
        assertThat(radio.receive().bytes).isEqualTo(byteArrayOf(9,8,7))
        radio.onCharacteristicChanged(gatt, c, byteArrayOf(1))
        radio.onConnectionStateChange(gatt, 0, BluetoothProfile.STATE_DISCONNECTED)
        assertThat(runCatching { radio.receive() }.exceptionOrNull()).isInstanceOf(SensorUnavailable::class.java)
        radio.close()
        radio.close()
        verify(gatt).disconnect()
        verify(gatt).close()
    }
}
