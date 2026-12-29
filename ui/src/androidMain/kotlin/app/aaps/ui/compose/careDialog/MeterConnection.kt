@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")

package app.aaps.ui.compose.careDialog

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Build
import java.util.UUID
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.withTimeoutOrNull

private fun uuid(short: String): UUID = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")
private val serviceId = uuid("1808")
private val cccd = uuid("2902")
private val measurement = uuid("2a18")
private val contextId = uuid("2a34")
private val control = uuid("2a52")
internal sealed interface MeterEvent {
    data object Connected : MeterEvent
    data object Discovered : MeterEvent
    data class Subscribed(val id: UUID) : MeterEvent
    data object Requested : MeterEvent
    data class Notification(val id: UUID, val data: ByteArray) : MeterEvent
}

private class MeterListener : BluetoothGattCallback() {
    val events = Channel<MeterEvent>(16)

    private fun report(event: MeterEvent, success: Boolean) {
        if (!success || !events.trySend(event).isSuccess) events.close()
    }

    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
        if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) events.close()
        else if (newState == BluetoothProfile.STATE_CONNECTED) report(MeterEvent.Connected, true)
    }

    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) =
        report(MeterEvent.Discovered, status == BluetoothGatt.GATT_SUCCESS)

    override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) =
        report(MeterEvent.Subscribed(descriptor.characteristic.uuid), status == BluetoothGatt.GATT_SUCCESS &&
            descriptor.uuid == cccd && descriptor.characteristic.service?.uuid == serviceId)

    override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) =
        report(MeterEvent.Requested, status == BluetoothGatt.GATT_SUCCESS &&
            characteristic.uuid == control && characteristic.service?.uuid == serviceId)

    override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        if (Build.VERSION.SDK_INT < 33) onCharacteristicChanged(gatt, characteristic, characteristic.value ?: byteArrayOf())
    }

    override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        if (characteristic.service?.uuid == serviceId)
            report(MeterEvent.Notification(characteristic.uuid, value.copyOf()), value.size in 1..64)
    }
}

@SuppressLint("MissingPermission")
private fun subscribe(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, indication: Boolean): Boolean {
    val descriptor = characteristic.getDescriptor(cccd) ?: return false
    val required = if (indication) BluetoothGattCharacteristic.PROPERTY_INDICATE else BluetoothGattCharacteristic.PROPERTY_NOTIFY
    if (characteristic.properties and required == 0 || !gatt.setCharacteristicNotification(characteristic, true)) return false
    val bytes = if (indication) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
    return if (Build.VERSION.SDK_INT >= 33) gatt.writeDescriptor(descriptor, bytes) == BluetoothStatusCodes.SUCCESS
    else descriptor.setValue(bytes) && gatt.writeDescriptor(descriptor)
}

/** Only the GLS "Report Stored Records / Last Record" request is available here. */
@SuppressLint("MissingPermission")
private fun requestLast(gatt: BluetoothGatt, racp: BluetoothGattCharacteristic): Boolean {
    if (racp.uuid != control || racp.properties and BluetoothGattCharacteristic.PROPERTY_WRITE == 0) return false
    val request = byteArrayOf(1, 6)
    val mode = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
    return if (Build.VERSION.SDK_INT >= 33) gatt.writeCharacteristic(racp, request, mode) == BluetoothStatusCodes.SUCCESS
    else {
        racp.writeType = mode
        racp.setValue(request) && gatt.writeCharacteristic(racp)
    }
}

@SuppressLint("MissingPermission")
private suspend fun reportLast(gatt: BluetoothGatt, listener: MeterListener): MeterResult {
    val events = listener.events
    if (events.receive() != MeterEvent.Connected || !gatt.discoverServices() || events.receive() != MeterEvent.Discovered)
        return MeterResult.Failed
    val service = gatt.services.singleOrNull { it.uuid == serviceId } ?: return MeterResult.Unsupported
    val sample = service.getCharacteristic(measurement) ?: return MeterResult.Unsupported
    val racp = service.getCharacteristic(control) ?: return MeterResult.Unsupported
    val context = service.getCharacteristic(contextId)
    for (c in listOfNotNull(sample, context, racp)) {
        if (!subscribe(gatt, c, c == racp) || events.receive() != MeterEvent.Subscribed(c.uuid)) return MeterResult.Failed
    }
    if (!requestLast(gatt, racp)) return MeterResult.Failed
    return collectMeterReport(events)
}

internal suspend fun collectMeterReport(events: ReceiveChannel<MeterEvent>): MeterResult {
    val report = MeterReport()
    var acknowledged = false
    var indication: ByteArray? = null
    while (true) {
        when (val event = events.receiveCatching().getOrNull() ?: return MeterResult.Failed) {
            MeterEvent.Requested -> if (acknowledged) return MeterResult.Failed else acknowledged = true
            is MeterEvent.Notification -> {
                if (indication != null) return MeterResult.Ambiguous
                when (event.id) {
                    measurement -> report.sample(event.data)
                    contextId -> report.context(event.data)
                    control -> indication = event.data
                    else -> return MeterResult.Failed
                }
            }
            else -> return MeterResult.Failed
        }
        if (acknowledged && indication != null) return report.finish(indication)
    }
}

@SuppressLint("MissingPermission")
internal suspend fun readLastMeter(context: Context, device: BluetoothDevice): MeterResult = try {
    withTimeoutOrNull(30_000L) {
        if (device.bondState != BluetoothDevice.BOND_BONDED) return@withTimeoutOrNull MeterResult.Failed
        val listener = MeterListener()
        val gatt = device.connectGatt(context.applicationContext, false, listener, BluetoothDevice.TRANSPORT_LE)
            ?: return@withTimeoutOrNull MeterResult.Failed
        try {
            reportLast(gatt, listener)
        } finally {
            listener.events.cancel()
            try { gatt.close() } catch (_: SecurityException) { /* permission was revoked */ }
        }
    } ?: MeterResult.Timeout
} catch (_: ClosedReceiveChannelException) { MeterResult.Failed }
catch (_: SecurityException) { MeterResult.Failed }
catch (_: IllegalArgumentException) { MeterResult.Failed }
catch (e: IllegalStateException) {
    if (e is kotlinx.coroutines.CancellationException) throw e
    MeterResult.Failed
}
