package app.aaps.pump.medtrum.ble

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.content.Context
import app.aaps.core.interfaces.pump.ble.BleTransport
import app.aaps.shared.tests.ble.BleTransportContract
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import java.util.UUID

/**
 * The Medtrum radio code against the shared Bluetooth contract. Medtrum tells its link and data through its own
 * `MedtrumBleCallback` and finds its characteristics by itself after a connect, so only the shared part of the contract
 * runs here.
 */
class MedtrumBleTransportContractTest : BleTransportContract() {

    override val profile = GattProfile(
        service = UUID.fromString("669A9001-0008-968F-E311-6050405558B3"),
        notify = UUID.fromString("669a9120-0008-968f-e311-6050405558b3"),
        write = UUID.fromString("669a9101-0008-968f-e311-6050405558b3")
    )
    override val advertisedName = "MT"
    override val reportsThroughListener = false

    override fun createTransport(context: Context, adapter: BluetoothAdapter): BleTransport = MedtrumBleTransportImpl(mock(), context, mock(), mock())

    private val scans get() = shadowOf(adapter.bluetoothLeScanner).scanCallbacks
    private val radio get() = transport as MedtrumBleTransport

    private fun advertisement(data: ByteArray = byteArrayOf(1, 0, 0, 0, 1, 1)): ScanResult {
        val record = mock<ScanRecord>()
        whenever(record.getManufacturerSpecificData(18305)).thenReturn(data)
        @Suppress("DEPRECATION")
        return ScanResult(device, record, -50, 0L)
    }

    @Test fun repeatedDiscoveryAndStaleFailureLeaveOnlyTheCurrentScan() {
        transport.scanner.startScan()
        val old = scans.single()
        repeat(30) { transport.scanner.startScan() }
        assertSame(old, scans.single())
        old.onScanResult(1, advertisement(byteArrayOf(1, 2)))
        transport.scanner.stopScan()
        transport.scanner.startScan()
        val current = scans.single()
        old.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        assertSame(current, scans.single())
        current.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        assertTrue(scans.isEmpty())
        transport.scanner.startScan()
        assertEquals(1, scans.size)
    }

    @Test fun onlyTheCurrentScanCanOpenALinkAndAnIncompleteAdvertisementCannotMatch() {
        val observer = mock<MedtrumBleCallback>()
        radio.setMedtrumCallback(observer)
        assertTrue(radio.connect("initial", 1))
        val old = scans.single()
        repeat(5) { assertTrue(radio.connect("wake", 1)) }
        assertSame(old, scans.single())
        radio.disconnect("stopped")
        verify(observer).onDisconnected()
        assertTrue(scans.isEmpty())
        assertTrue(radio.connect("replacement", 1))
        val current = scans.single()
        old.onScanResult(1, advertisement())
        old.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        for (size in 0..5) current.onScanResult(1, advertisement(byteArrayOf(1, 0, 0, 0, 1).copyOf(size)))
        current.onScanResult(1, advertisement(byteArrayOf(2, 0, 0, 0, 1, 1)))
        assertSame(current, scans.single())
        assertTrue(shadowOf(device).bluetoothGatts.isEmpty())
        current.onScanResult(1, advertisement())
        current.onScanResult(1, advertisement())
        assertTrue(scans.isEmpty())
        assertEquals(1, shadowOf(device).bluetoothGatts.size)
        verify(observer).onDisconnected()
    }

    @Test fun failureAndRevokedPermissionsRetireTheCallbackWithoutConnecting() {
        val observer = mock<MedtrumBleCallback>()
        radio.setMedtrumCallback(observer)
        assertTrue(radio.connect("first", 1))
        val failed = scans.single()
        failed.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        failed.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        verify(observer).onDisconnected()
        assertTrue(scans.isEmpty())
        assertTrue(radio.connect("next", 1))
        val revoked = scans.single()
        shadowOf(context).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        revoked.onScanResult(1, advertisement())
        shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        revoked.onScanResult(1, advertisement())
        assertTrue(scans.isEmpty())
        assertTrue(shadowOf(device).bluetoothGatts.isEmpty())
        verify(observer, org.mockito.kotlin.times(2)).onDisconnected()
    }

    @Test fun releasingTheServiceRetiresItsPendingConnectionSearch() {
        val observer = mock<MedtrumBleCallback>()
        radio.setMedtrumCallback(observer)
        assertTrue(radio.connect("initial", 1))
        val pending = scans.single()
        radio.setMedtrumCallback(null)
        pending.onScanResult(1, advertisement())
        assertTrue(scans.isEmpty())
        assertTrue(shadowOf(device).bluetoothGatts.isEmpty())
        verifyNoInteractions(observer)
    }

    // The real Medtrum transport uses its own callback instead of the generic listener.
    private fun openLink(): BluetoothGatt {
        assertTrue(transport.gatt.connect(device.address))
        return shadowOf(device).bluetoothGatts.last()
    }

    @Suppress("DEPRECATION")
    @Test fun currentLinkFindsBothCharacteristicsAndCompletesItsOwnNotificationSetup() {
        val observer = mock<MedtrumBleCallback>()
        (transport as MedtrumBleTransport).setMedtrumCallback(observer)
        val link = openLink()
        val shadow = shadowOf(link)
        val cccd = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val service = BluetoothGattService(profile.service, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        fun characteristic(id: UUID, properties: Int) = BluetoothGattCharacteristic(id, properties,
            BluetoothGattCharacteristic.PERMISSION_READ or BluetoothGattCharacteristic.PERMISSION_WRITE).also {
            it.addDescriptor(BluetoothGattDescriptor(cccd,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
            service.addCharacteristic(it)
            shadow.allowCharacteristicNotification(it)
        }
        val read = characteristic(profile.notify, BluetoothGattCharacteristic.PROPERTY_NOTIFY)
        val write = characteristic(profile.write, BluetoothGattCharacteristic.PROPERTY_WRITE or
            BluetoothGattCharacteristic.PROPERTY_INDICATE)
        shadow.addDiscoverableService(service)
        assertFalse(transport.gatt.findCharacteristics())
        shadow.gattCallback.onConnectionStateChange(link, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        await("both Medtrum characteristics") { transport.gatt.findCharacteristics() }
        val descriptor = write.getDescriptor(cccd)
        assertArrayEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE, read.getDescriptor(cccd).value)
        assertArrayEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE, descriptor.value)
        shadow.gattCallback.onDescriptorRead(link, read.getDescriptor(cccd), BluetoothGatt.GATT_SUCCESS)
        val indication = descriptor.value.copyOf()
        descriptor.value = BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        shadow.gattCallback.onDescriptorRead(link, descriptor, BluetoothGatt.GATT_SUCCESS, indication)
        shadow.gattCallback.onDescriptorRead(link, descriptor, BluetoothGatt.GATT_SUCCESS, indication)
        verify(observer).onConnected()
        val synthetic = byteArrayOf(5,6,7,8)
        transport.gatt.writeCharacteristic(synthetic)
        await("fake GATT recorded the bytes") { shadow.latestWrittenBytes?.contentEquals(synthetic) == true }
        shadow.gattCallback.onConnectionStateChange(link, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)
        assertFalse(transport.gatt.findCharacteristics())
        verify(observer).onDisconnected()
    }

    @Test fun obsoleteGattCannotReportNotificationsOrFailuresOnReplacementLink() {
        val observer = mock<MedtrumBleCallback>()
        (transport as MedtrumBleTransport).setMedtrumCallback(observer)
        val old = openLink()
        val callback = shadowOf(old).gattCallback
        transport.gatt.close()
        val current = openLink()
        assertNotSame(old, current)
        val read = BluetoothGattCharacteristic(profile.notify, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        val write = BluetoothGattCharacteristic(profile.write, BluetoothGattCharacteristic.PROPERTY_WRITE, 0)
        @Suppress("DEPRECATION")
        read.value = byteArrayOf(11)
        @Suppress("DEPRECATION")
        callback.onCharacteristicChanged(old, read)
        callback.onCharacteristicWrite(old, write, BluetoothGatt.GATT_FAILURE)
        callback.onConnectionStateChange(old, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)
        verifyNoInteractions(observer)
        val now = shadowOf(current).gattCallback
        now.onCharacteristicWrite(current, read, BluetoothGatt.GATT_FAILURE)
        verifyNoInteractions(observer)
        @Suppress("DEPRECATION")
        now.onCharacteristicChanged(current, read)
        verify(observer).onNotification(byteArrayOf(11))
        now.onCharacteristicWrite(current, write, BluetoothGatt.GATT_FAILURE)
        verify(observer).onSendMessageError("onCharacteristicWrite failure", true)
        now.onConnectionStateChange(current, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)
        verify(observer).onDisconnected()
    }

    @Test fun aClosingLinkCannotSendDelayedDataAndDetachingReleasesTheRadioThread() {
        val observer = mock<MedtrumBleCallback>()
        radio.setMedtrumCallback(observer)
        val link = openLink()
        val field = MedtrumBleTransportImpl::class.java.getDeclaredField("ioHandler").apply { isAccessible = true }
        assertEquals(null, field.get(transport))
        val queued = byteArrayOf(21, 22)
        val firstHandler = synchronized(transport) {
            transport.gatt.writeCharacteristic(queued)
            transport.gatt.disconnect()
            field.get(transport) as android.os.Handler
        }
        val drained = java.util.concurrent.CountDownLatch(1)
        assertTrue(firstHandler.postDelayed({ drained.countDown() }, 60L))
        await("radio processed the previously queued job") { drained.count == 0L }
        assertFalse(shadowOf(link).latestWrittenBytes?.contentEquals(queued) == true)
        radio.setMedtrumCallback(null)
        assertEquals(null, field.get(transport))
        radio.setMedtrumCallback(observer)
        openLink()
        transport.gatt.writeCharacteristic(queued)
        assertNotSame(firstHandler, field.get(transport))
        assertTrue(field.get(transport) is android.os.Handler)
        radio.setMedtrumCallback(null)
    }

    @Test fun failedDiscoveryDoesNotPublishConnectionOrHoldTheGatt() {
        val observer = mock<MedtrumBleCallback>()
        radio.setMedtrumCallback(observer)
        val current = openLink()
        val link = shadowOf(current)
        link.gattCallback.onServicesDiscovered(current, BluetoothGatt.GATT_FAILURE)
        link.gattCallback.onServicesDiscovered(current, BluetoothGatt.GATT_SUCCESS)
        verify(observer).onDisconnected()
        org.mockito.kotlin.verifyNoMoreInteractions(observer)
        assertTrue(link.isClosed)
        assertFalse(transport.gatt.findCharacteristics())
    }

    @Test fun revokedPermissionRetiresLinkBeforeTheNextServiceArrives() {
        val observer = mock<MedtrumBleCallback>()
        radio.setMedtrumCallback(observer)
        val old = openLink()
        val oldCallback = shadowOf(old).gattCallback
        shadowOf(context).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        radio.disconnect("revoked")
        shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        verify(observer).onDisconnected()
        val next = mock<MedtrumBleCallback>()
        radio.setMedtrumCallback(next)
        val replacement = openLink()
        assertNotSame(old, replacement)
        oldCallback.onServicesDiscovered(old, BluetoothGatt.GATT_FAILURE)
        verifyNoInteractions(next)
        radio.setMedtrumCallback(null)
        assertTrue(shadowOf(replacement).isClosed)
    }

    @Test fun invalidWizardAddressNeverOpensAGattAndTheNextAttemptCanScan() {
        radio.setCachedAddress("invalid")
        assertFalse(radio.connect("wizard", 1))
        assertTrue(shadowOf(device).bluetoothGatts.isEmpty())
        assertTrue(radio.connect("scan", 1))
        assertEquals(1, scans.size)
        radio.disconnect("done")
    }

    @Test fun incompleteIndicationDoesNotReachPacketAssemblyOrRequestARetry() {
        val observer = mock<MedtrumBleCallback>()
        radio.setMedtrumCallback(observer)
        val link = openLink()
        val write = BluetoothGattCharacteristic(profile.write, BluetoothGattCharacteristic.PROPERTY_INDICATE, 0)
        for (size in 1..4)
            shadowOf(link).gattCallback.onCharacteristicChanged(link, write, ByteArray(size))
        verify(observer, org.mockito.kotlin.times(4)).onSendMessageError("Incomplete indication", false)
        org.mockito.kotlin.verifyNoMoreInteractions(observer)
    }

    @Test fun api33ReportsTheCallbackSnapshotInsteadOfTheReusedCharacteristicBuffer() {
        val observer = mock<MedtrumBleCallback>()
        (transport as MedtrumBleTransport).setMedtrumCallback(observer)
        val link = openLink()
        val read = BluetoothGattCharacteristic(profile.notify, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        @Suppress("DEPRECATION")
        read.value = byteArrayOf(33)
        val snapshot = byteArrayOf(42)
        shadowOf(link).gattCallback.onCharacteristicChanged(link, read, snapshot)
        snapshot[0] = 0
        verify(observer).onNotification(byteArrayOf(42))
    }
}
