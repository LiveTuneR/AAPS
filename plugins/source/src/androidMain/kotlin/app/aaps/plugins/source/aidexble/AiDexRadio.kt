package app.aaps.plugins.source.aidexble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import java.io.Closeable
import java.util.UUID

private fun uuid(short: String) = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")
internal val CGM_SERVICE = uuid("181f")
internal val SESSION_TIME = uuid("2aaa")
internal val PAIR_PORT = uuid("f001")
internal val CONTROL_PORT = uuid("f002")
internal val DATA_PORT = uuid("f003")
private val CLIENT_CONFIG = uuid("2902")

internal fun hasRadioAccess(context: Context): Boolean {
    val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    return permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
}

internal fun isSelectedSensor(label: String?, serial: String) =
    serial.matches(Regex("[A-Z0-9]{6,24}")) && label?.uppercase()?.endsWith(serial) == true

internal class SensorUnavailable(val problem: AiDexState) : Exception(problem.name)

@SuppressLint("MissingPermission")
internal suspend fun findSensor(context: Context, serial: String): BluetoothDevice {
    if (!hasRadioAccess(context)) throw SensorUnavailable(AiDexState.PERMISSION)
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    if (adapter?.isEnabled != true) throw SensorUnavailable(AiDexState.RADIO_OFF)
    val paired = adapter.bondedDevices.filter { isSelectedSensor(it.name, serial) }
    if (paired.size == 1) return paired.single()
    if (paired.size > 1) throw SensorUnavailable(AiDexState.MULTIPLE)
    val scanner = adapter.bluetoothLeScanner ?: throw SensorUnavailable(AiDexState.RADIO_OFF)
    val found = CompletableDeferred<BluetoothDevice>()
    val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (isSelectedSensor(result.scanRecord?.deviceName ?: result.device.name, serial))
                found.complete(result.device)
        }
        override fun onScanFailed(errorCode: Int) {
            found.completeExceptionally(SensorUnavailable(AiDexState.NO_SIGNAL))
        }
    }
    val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(CGM_SERVICE)).build())
    try {
        scanner.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(), callback)
        return withTimeout(24_000L) { found.await() }
    } finally {
        runCatching { scanner.stopScan(callback) }
    }
}

internal data class SensorEvent(val port: UUID, val bytes: ByteArray)

internal interface AiDexLink : Closeable {
    suspend fun enable(port: UUID)
    suspend fun read(port: UUID): ByteArray
    suspend fun write(port: UUID, bytes: ByteArray)
    suspend fun receive(): SensorEvent
}

/** One owner per connection. Only one GATT operation is outstanding. Each byte array
 * is copied at the callback, before the Bluetooth stack can reuse its characteristic. */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION", "OVERRIDE_DEPRECATION_WARNING")
@SuppressLint("MissingPermission")
internal class AiDexRadio : BluetoothGattCallback(), AiDexLink {
    private enum class Op { CONNECT, DISCOVER, MTU, SUBSCRIBE, READ, WRITE }
    private data class Ack(val op: Op, val port: UUID?, val result: Int, val bytes: ByteArray? = null)
    private val acks = Channel<Ack>(4)
    private val events = Channel<SensorEvent>(64)
    @Volatile private var owner: BluetoothGatt? = null
    @Volatile private var stopped = false

    suspend fun open(context: Context, device: BluetoothDevice) {
        if (!hasRadioAccess(context)) throw SensorUnavailable(AiDexState.PERMISSION)
        val gatt = device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE)
            ?: throw SensorUnavailable(AiDexState.NO_SIGNAL)
        owner = gatt
        expect(Op.CONNECT)
        check(gatt.discoverServices())
        expect(Op.DISCOVER)
        if (gatt.getService(CGM_SERVICE) == null) throw SensorUnavailable(AiDexState.UNSUPPORTED)
        if (gatt.requestMtu(247)) expect(Op.MTU)
        listOf(PAIR_PORT, CONTROL_PORT, DATA_PORT, SESSION_TIME).forEach { characteristic(it) }
    }

    private fun characteristic(port: UUID) = owner?.getService(CGM_SERVICE)?.getCharacteristic(port)
        ?: throw SensorUnavailable(AiDexState.UNSUPPORTED)

    private suspend fun expect(op: Op, port: UUID? = null): Ack {
        val ack = withTimeout(20_000L) { acks.receive() }
        if (failed || stopped) throw SensorUnavailable(AiDexState.NO_SIGNAL)
        if (ack.result == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION ||
            ack.result == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION) throw SensorUnavailable(AiDexState.BOND)
        if (ack.op != op || ack.port != port || ack.result != BluetoothGatt.GATT_SUCCESS)
            throw SensorUnavailable(AiDexState.NO_SIGNAL)
        return ack
    }

    override suspend fun enable(port: UUID) {
        val gatt = checkNotNull(owner)
        val c = characteristic(port)
        val d = c.getDescriptor(CLIENT_CONFIG) ?: throw SensorUnavailable(AiDexState.UNSUPPORTED)
        check(gatt.setCharacteristicNotification(c, true))
        val value = when {
            c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            else -> throw SensorUnavailable(AiDexState.UNSUPPORTED)
        }
        if (Build.VERSION.SDK_INT >= 33) check(gatt.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS)
        else check(d.setValue(value) && gatt.writeDescriptor(d))
        expect(Op.SUBSCRIBE, port)
    }

    override suspend fun read(port: UUID): ByteArray {
        check(checkNotNull(owner).readCharacteristic(characteristic(port)))
        return checkNotNull(expect(Op.READ, port).bytes)
    }

    override suspend fun write(port: UUID, bytes: ByteArray) {
        require(port == PAIR_PORT || port == CONTROL_PORT)
        val gatt = checkNotNull(owner)
        val c = characteristic(port)
        val mode = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        if (Build.VERSION.SDK_INT >= 33) check(gatt.writeCharacteristic(c, bytes, mode) == BluetoothStatusCodes.SUCCESS)
        else {
            c.writeType = mode
            check(c.setValue(bytes) && gatt.writeCharacteristic(c))
        }
        expect(Op.WRITE, port)
    }

    override suspend fun receive(): SensorEvent {
        val event = events.receive()
        if (failed || stopped) throw SensorUnavailable(AiDexState.NO_SIGNAL)
        return event
    }

    private fun ack(gatt: BluetoothGatt, op: Op, result: Int, port: UUID? = null, bytes: ByteArray? = null) {
        if (stopped || (owner !== gatt && !(owner == null && op == Op.CONNECT))) return
        if (acks.trySend(Ack(op, port, result, bytes?.copyOf())).isFailure) fail()
    }

    private fun push(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, bytes: ByteArray) {
        if (stopped || owner !== gatt) return
        if (events.trySend(SensorEvent(c.uuid, bytes.copyOf())).isFailure) fail()
    }

    @Volatile private var failed = false

    private fun fail() {
        failed = true
        val failure = SensorUnavailable(AiDexState.NO_SIGNAL)
        acks.close(failure)
        events.close(failure)
    }

    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
        if (stopped || (owner != null && owner !== gatt)) return
        if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS)
            ack(gatt, Op.CONNECT, status)
        else if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) fail()
    }

    override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) = ack(gatt, Op.MTU, status)
    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = ack(gatt, Op.DISCOVER, status)
    override fun onDescriptorWrite(gatt: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) =
        ack(gatt, Op.SUBSCRIBE, status, d.characteristic.uuid)
    override fun onCharacteristicWrite(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
        ack(gatt, Op.WRITE, status, c.uuid)
    override fun onCharacteristicRead(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
        ack(gatt, Op.READ, status, c.uuid, value)
    override fun onCharacteristicRead(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
        if (Build.VERSION.SDK_INT < 33) ack(gatt, Op.READ, status, c.uuid, c.value)
    }
    override fun onCharacteristicChanged(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
        push(gatt, c, value)
    override fun onCharacteristicChanged(gatt: BluetoothGatt, c: BluetoothGattCharacteristic) {
        if (Build.VERSION.SDK_INT < 33) c.value?.let { push(gatt, c, it) }
    }

    override fun close() {
        stopped = true
        val gatt = owner
        owner = null
        acks.cancel()
        events.cancel()
        if (gatt != null) {
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }
    }
}
