package app.aaps.pump.medtrum.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.core.app.ActivityCompat
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.pump.ble.BleAdapter
import app.aaps.core.interfaces.pump.ble.BleGatt
import app.aaps.core.interfaces.pump.ble.BleScanner
import app.aaps.core.interfaces.pump.ble.BleTransportListener
import app.aaps.core.interfaces.pump.ble.PairingState
import app.aaps.core.interfaces.pump.ble.ScannedDevice
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventShowSnackbar
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.medtrum.comm.ManufacturerData
import app.aaps.pump.medtrum.comm.ReadDataPacket
import app.aaps.pump.medtrum.comm.WriteCommandPackets
import app.aaps.pump.medtrum.keys.MedtrumBooleanKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@SuppressLint("MissingPermission")
@ContributesBinding(AppScope::class, binding = binding<MedtrumBleTransport>())
@SingleIn(AppScope::class)
@Inject
class MedtrumBleTransportImpl(
    private val aapsLogger: AAPSLogger,
    private val context: Context,
    private val preferences: Preferences,
    private val rxBus: RxBus
) : MedtrumBleTransport {

    companion object {

        private const val WRITE_DELAY_MILLIS = 10L
        private const val SERVICE_UUID = "669A9001-0008-968F-E311-6050405558B3"
        private const val READ_UUID = "669a9120-0008-968f-e311-6050405558b3"
        private const val WRITE_UUID = "669a9101-0008-968f-e311-6050405558b3"
        private const val CONFIG_UUID = "00002902-0000-1000-8000-00805f9b34fb"
        private const val NEEDS_ENABLE_NOTIFICATION = 0x10
        private const val NEEDS_ENABLE_INDICATION = 0x20
        private const val NEEDS_ENABLE = NEEDS_ENABLE_NOTIFICATION or NEEDS_ENABLE_INDICATION
        private const val MANUFACTURER_ID = 18305
    }

    // `by lazy`: Metro owns this class now and builds it when the graph resolves, and starting a
    // HandlerThread there both breaks the plain-JVM graph tests and starts a thread for users who
    // never touch a Medtrum pump.
    // Accessed only from synchronized link setup, write and detach. Ordinary reconnects
    // reuse this handler, but switching away from Medtrum does not keep a radio thread.
    private var ioHandler: Handler? = null
    private val handler: Handler
        get() = ioHandler ?: Handler(HandlerThread("MedtrumBleHandler").also { it.start() }.looper).also { ioHandler = it }
    private val bluetoothAdapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager?)?.adapter

    // GATT state
    @Volatile private var bluetoothGatt: BluetoothGatt? = null
    @Volatile private var uartRead: BluetoothGattCharacteristic? = null
    @Volatile private var uartWrite: BluetoothGattCharacteristic? = null
    private var readyReported = false
    private var closing = false
    private val enabledDescriptors = mutableSetOf<UUID>()

    // Connection tracking
    private var isConnected = false
    private var isConnecting = false

    // Write/read packet reassembly
    private var writePackets: WriteCommandPackets? = null
    private var writeSequenceNumber = 0
    @Volatile private var readPacket: ReadDataPacket? = null
    private val readLock = Any()

    // Cached device for reconnection (in-memory, cleared on app restart → triggers new scan)
    private var cachedDeviceAddress: String? = null
    private var cachedDeviceSN: Long = 0

    // Address pre-seeded from wizard BLE scan selection (consumed on first connect)
    private var wizardSelectedAddress: String? = null

    // Callbacks / listeners
    @Volatile private var medtrumCallback: MedtrumBleCallback? = null
    private var transportListener: BleTransportListener? = null

    // Connection scan callback (auto-connects on SN match)
    private var connectionScanCallback: ScanCallback? = null
    // The setup wizard and the connection search have different owners and locks.
    private val scanOwners = ConcurrentHashMap<ScanCallback, BluetoothLeScanner>()

    // --- BleTransport ---

    override val adapter: BleAdapter = MedtrumAdapterImpl()
    override val scanner: BleScanner = MedtrumScannerImpl()
    override val gatt: BleGatt = MedtrumGattImpl()

    private val _pairingState = MutableStateFlow(PairingState())
    override val pairingState: StateFlow<PairingState> = _pairingState

    override fun updatePairingState(state: PairingState) {
        _pairingState.value = state
    }

    override fun setListener(listener: BleTransportListener?) {
        transportListener = listener
    }

    // --- MedtrumBleTransport ---

    @Synchronized
    override fun setMedtrumCallback(callback: MedtrumBleCallback?) {
        medtrumCallback = callback
        if (callback == null) {
            stopConnectionScan()
            isConnecting = false
            // This app-scoped transport must not hand the old service's link to its replacement.
            if (bluetoothGatt != null) gatt.close()
            ioHandler?.let {
                it.removeCallbacksAndMessages(null)
                it.looper.quitSafely()
            }
            ioHandler = null
        }
    }

    @Synchronized
    override fun setCachedAddress(address: String) {
        wizardSelectedAddress = address
    }

    @Synchronized
    override fun connect(from: String, deviceSN: Long): Boolean {
        if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT) || !hasPermission(Manifest.permission.BLUETOOTH_SCAN)) {
            if (connectionScanCallback != null) {
                stopConnectionScan()
                isConnecting = false
            }
            rxBus.send(EventShowSnackbar(context.getString(app.aaps.core.ui.R.string.need_connect_permission), EventShowSnackbar.Type.Error))
            aapsLogger.error(LTag.PUMPBTCOMM, "missing permission: $from")
            return false
        }
        if (bluetoothAdapter == null) {
            rxBus.send(EventShowSnackbar(context.getString(app.aaps.core.ui.R.string.ble_not_supported), EventShowSnackbar.Type.Error))
            aapsLogger.error(LTag.PUMPBTCOMM, "no BluetoothAdapter: $from")
            return false
        }

        // A second queue wake-up must not replace the only reference to a running radio scan.
        if (connectionScanCallback != null && isConnecting && cachedDeviceSN == deviceSN && wizardSelectedAddress == null) return true
        stopConnectionScan()
        isConnected = false
        isConnecting = true
        writePackets = null
        readPacket = null

        val wizardAddr = wizardSelectedAddress?.also { wizardSelectedAddress = null }
        when {
            wizardAddr != null                                        -> {
                aapsLogger.debug(LTag.PUMPBTCOMM, "Using wizard-selected address")
                cachedDeviceAddress = wizardAddr
                cachedDeviceSN = deviceSN
                return openAddress(wizardAddr)
            }

            cachedDeviceAddress != null && cachedDeviceSN == deviceSN -> {
                aapsLogger.debug(LTag.PUMPBTCOMM, "Skipping scan, connecting directly to cached address")
                return openAddress(checkNotNull(cachedDeviceAddress))
            }

            else                                                      -> {
                aapsLogger.debug(LTag.PUMPBTCOMM, "No cached address, scanning for selected pump")
                cachedDeviceAddress = null
                cachedDeviceSN = deviceSN
                if (!startConnectionScan(deviceSN)) {
                    isConnecting = false
                    return false
                }
            }
        }
        return true
    }

    @Synchronized
    override fun disconnect(from: String) {
        // Retire the callback even if Android no longer lets us call stopScan.
        if (connectionScanCallback != null) {
            isConnecting = false
            stopConnectionScan()
            if (bluetoothGatt == null) {
                medtrumCallback?.onDisconnected()
                return
            }
        }
        if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
            aapsLogger.error(LTag.PUMPBTCOMM, "missing permission: $from")
            bluetoothGatt?.let { retireLink(it) }
            return
        }
        aapsLogger.debug(LTag.PUMPBTCOMM, "disconnect from: $from")
        if (isConnecting) {
            isConnecting = false
            SystemClock.sleep(100)
        }
        if (isConnected) {
            aapsLogger.debug(LTag.PUMPBTCOMM, "Connected, disconnecting")
            gatt.disconnect()
        } else {
            aapsLogger.debug(LTag.PUMPBTCOMM, "Not connected, closing gatt")
            gatt.close()
            isConnected = false
            medtrumCallback?.onDisconnected()
        }
    }

    @Synchronized
    override fun sendMessage(message: ByteArray) {
        if (closing || bluetoothGatt == null) {
            medtrumCallback?.onSendMessageError("Link not available", false)
            return
        }
        aapsLogger.debug(LTag.PUMPBTCOMM, "sendMessage: ${message.size} bytes")
        if (writePackets?.allPacketsConsumed() == false) {
            aapsLogger.error(LTag.PUMPBTCOMM, "sendMessage: previous packets not consumed, dropping")
            return
        }
        writePackets = WriteCommandPackets(message, writeSequenceNumber)
        writeSequenceNumber = (writeSequenceNumber + 1) % 256
        val first = writePackets?.getNextPacket()
        if (first != null) {
            writeCharacteristicInternal(uartWriteChar, first)
        } else {
            aapsLogger.error(LTag.PUMPBTCOMM, "sendMessage: error building write packet")
            medtrumCallback?.onSendMessageError("error in writePacket!", false)
        }
    }

    // --- GATT callback ---

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            onConnectionStateChangeSynchronized(gatt, status, newState)
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (gatt !== bluetoothGatt) return
            aapsLogger.debug(LTag.PUMPBTCOMM, "onServicesDiscovered status: $status")
            if (status == BluetoothGatt.GATT_SUCCESS) findCharacteristic(gatt)
            else setupFailed(gatt, "service discovery")
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            onCharacteristicChanged(gatt, characteristic, characteristic.value ?: return)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (gatt !== bluetoothGatt || value.isEmpty()) return
            aapsLogger.debug(LTag.PUMPBTCOMM, "onCharacteristicChanged UUID: ${characteristic.uuid}")
            when (characteristic.uuid) {
                UUID.fromString(READ_UUID)  -> medtrumCallback?.onNotification(value.copyOf())
                UUID.fromString(WRITE_UUID) -> handleIndication(gatt, value.copyOf())
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (gatt !== bluetoothGatt || characteristic.uuid != UUID.fromString(WRITE_UUID)) return
            aapsLogger.debug(LTag.PUMPBTCOMM, "onCharacteristicWrite status: $status")
            synchronized(this@MedtrumBleTransportImpl) {
                if (gatt !== bluetoothGatt || closing) return
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    writePackets?.let { packets ->
                        synchronized(packets) {
                            val next = packets.getNextPacket()
                            if (next != null) writeCharacteristicInternal(uartWriteChar, next)
                        }
                    }
                } else {
                    medtrumCallback?.onSendMessageError("onCharacteristicWrite failure", true)
                }
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt?, descriptor: BluetoothGattDescriptor?, status: Int) {
            if (gatt == null || gatt !== bluetoothGatt) return
            aapsLogger.debug(LTag.PUMPBTCOMM, "onDescriptorWrite status: $status")
            if (status == BluetoothGatt.GATT_SUCCESS) readDescriptor(gatt, descriptor)
            else setupFailed(gatt, "descriptor write")
        }

        override fun onDescriptorRead(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            checkDescriptor(gatt, descriptor, status, descriptor.value)
        }

        override fun onDescriptorRead(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int, value: ByteArray) {
            checkDescriptor(gatt, descriptor, status, value)
        }
    }

    // --- Internal helpers ---

    private fun handleIndication(owner: BluetoothGatt, value: ByteArray) {
        synchronized(readLock) {
            if (owner !== bluetoothGatt) return
            // The reassembler requires a four-byte header and a trailing checksum.
            if (value.size < 5) {
                readPacket = null
                medtrumCallback?.onSendMessageError("Incomplete indication", false)
                return
            }
            if (readPacket == null) {
                readPacket = ReadDataPacket(value)
            } else {
                readPacket?.addData(value)
            }
            if (readPacket?.allDataReceived() == true) {
                if (readPacket?.failed() == true) {
                    medtrumCallback?.onSendMessageError("ReadDataPacket failed", false)
                } else {
                    readPacket?.getData()?.let { medtrumCallback?.onIndication(it) }
                }
                readPacket = null
            }
        }
    }

    @Synchronized
    private fun openAddress(address: String): Boolean {
        val opened = try {
            bluetoothAdapter?.getRemoteDevice(address)?.let(::connectGatt) == true
        } catch (_: IllegalArgumentException) {
            cachedDeviceAddress = null
            false
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
        if (!opened) isConnecting = false
        return opened
    }

    // connectGatt(Context, ...) is deprecated from API 37 in favour of an overload taking
    // BluetoothGattConnectionSettings, a class that does not exist below API 37 while our minSdk is 31.
    // This module does not depend on :core:utils, so it cannot use connectGattCompat from there.
    @Suppress("DEPRECATION")
    @Synchronized
    private fun connectGatt(device: BluetoothDevice): Boolean {
        if (bluetoothGatt == null) {
            writeSequenceNumber = 0
            closing = false
            readyReported = false
            enabledDescriptors.clear()
            bluetoothGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            return bluetoothGatt != null
        } else {
            aapsLogger.error(LTag.PUMPBTCOMM, "connectGatt: gatt already exists, disconnecting first")
            disconnect("connectGatt conflict")
            return false
        }
    }

    @Synchronized
    private fun setupFailed(owner: BluetoothGatt, stage: String) {
        if (owner !== bluetoothGatt || readyReported) return
        aapsLogger.warn(LTag.PUMPBTCOMM, "Bluetooth setup failed at $stage")
        retireLink(owner)
    }

    @Synchronized
    private fun retireLink(owner: BluetoothGatt) {
        if (owner !== bluetoothGatt) return
        gatt.close()
        medtrumCallback?.onDisconnected()
    }

    private inline fun setupStep(owner: BluetoothGatt, stage: String, request: () -> Boolean) {
        val issued = try {
            request()
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
        if (!issued) setupFailed(owner, stage)
    }

    @Synchronized
    private fun onConnectionStateChangeSynchronized(callbackGatt: BluetoothGatt, status: Int, newState: Int) {
        aapsLogger.debug(LTag.PUMPBTCOMM, "onConnectionStateChange newState: $newState status: $status")
        if (callbackGatt !== bluetoothGatt) {
            // Late callback from a connection we have already given up. Close that one and keep
            // the current connection untouched.
            aapsLogger.warn(LTag.PUMPBTCOMM, "Callback from an old gatt, closing it")
            try { callbackGatt.close() } catch (_: SecurityException) { }
            return
        }
        if (newState == BluetoothProfile.STATE_CONNECTED) {
            if (closing || isConnected) return
            if (status != BluetoothGatt.GATT_SUCCESS) return setupFailed(callbackGatt, "connection")
            isConnected = true
            isConnecting = false
            setupStep(callbackGatt, "service discovery") { callbackGatt.discoverServices() }
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
            if (isConnecting) {
                val resetDevice = preferences.get(MedtrumBooleanKey.MedtrumScanOnConnectionErrors)
                if (resetDevice) {
                    aapsLogger.warn(LTag.PUMPBTCOMM, "Disconnected while connecting, resetting cached address")
                    cachedDeviceAddress = null
                }
                SystemClock.sleep(2000)
            }
            // Our own BleGatt, not the BluetoothGatt from the callback: it closes the gatt, gives
            // the Bluetooth stack time to settle and clears the cached gatt and characteristics.
            gatt.close()
            isConnected = false
            isConnecting = false
            medtrumCallback?.onDisconnected()
            aapsLogger.debug(LTag.PUMPBTCOMM, "Device disconnected")
        }
    }

    @Suppress("DEPRECATION")
    @Synchronized
    private fun setCharacteristicNotification(owner: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        if (owner !== bluetoothGatt || closing || readyReported) return
        val descriptor = characteristic.getDescriptor(UUID.fromString(CONFIG_UUID))
            ?: return setupFailed(owner, "missing descriptor")
        setupStep(owner, "notifications") {
            descriptor.value = if (characteristic.properties and NEEDS_ENABLE_NOTIFICATION > 0)
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            owner.setCharacteristicNotification(characteristic, true) && owner.writeDescriptor(descriptor)
        }
    }

    @Synchronized
    private fun readDescriptor(owner: BluetoothGatt, descriptor: BluetoothGattDescriptor?) {
        if (owner !== bluetoothGatt) return
        if (closing || readyReported) return
        if (descriptor == null) return setupFailed(owner, "missing descriptor")
        setupStep(owner, "descriptor read") { owner.readDescriptor(descriptor) }
    }

    @Synchronized
    private fun checkDescriptor(owner: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int, value: ByteArray?) {
        if (owner !== bluetoothGatt || closing || readyReported || descriptor.uuid.toString() != CONFIG_UUID) return
        val channel = descriptor.characteristic ?: return
        if (channel !== uartRead && channel !== uartWrite) return
        val expected = if (channel.properties and NEEDS_ENABLE_NOTIFICATION > 0)
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        if (status != BluetoothGatt.GATT_SUCCESS || !expected.contentEquals(value))
            return setupFailed(owner, "descriptor confirmation")
        // Writing a local descriptor value does not prove that the pump accepted the other channel.
        enabledDescriptors.add(channel.uuid)
        if (enabledDescriptors.size != 2) return
        val address = try {
            owner.device.address
        } catch (_: SecurityException) {
            return setupFailed(owner, "address permission")
        }
        readyReported = true
        aapsLogger.debug(LTag.PUMPBTCOMM, "All notifications enabled, connected!")
        cachedDeviceAddress = address
        medtrumCallback?.onConnected()
    }

    @Synchronized
    private fun findCharacteristic(owner: BluetoothGatt) {
        if (owner !== bluetoothGatt || closing || readyReported) return
        val service = owner.getService(UUID.fromString(SERVICE_UUID)) ?: return setupFailed(owner, "missing service")
        fun hasChannel(key: String) = service.characteristics.any { it.uuid.toString() == key && it.properties and NEEDS_ENABLE > 0 }
        if (!hasChannel(READ_UUID) || !hasChannel(WRITE_UUID)) return setupFailed(owner, "missing characteristics")
        service.characteristics.forEachIndexed { i, char ->
            val uuid = char.uuid.toString()
            if (READ_UUID == uuid || WRITE_UUID == uuid) {
                handler.postDelayed({
                    synchronized(this) {
                        if (owner !== bluetoothGatt || closing || readyReported || char === uartRead || char === uartWrite) return@synchronized
                        if (READ_UUID == uuid) uartRead = char
                        if (WRITE_UUID == uuid) uartWrite = char
                        setCharacteristicNotification(owner, char)
                    }
                }, i * 600L)
            }
        }
    }

    @Suppress("DEPRECATION")
    @Synchronized
    private fun writeCharacteristicInternal(characteristic: BluetoothGattCharacteristic, data: ByteArray) {
        val owner = bluetoothGatt ?: return handleNotInitialized()
        if (closing) return
        handler.postDelayed({
            synchronized(this) {
                if (owner !== bluetoothGatt || closing) return@synchronized
                if (bluetoothAdapter == null) {
                    handleNotInitialized()
                } else {
                    characteristic.value = data
                    characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    aapsLogger.debug(LTag.PUMPBTCOMM, "writeCharacteristic: ${data.size} bytes")
                    val issued = try {
                        owner.writeCharacteristic(characteristic)
                    } catch (_: SecurityException) {
                        retireLink(owner)
                        return@synchronized
                    } catch (_: IllegalStateException) {
                        retireLink(owner)
                        return@synchronized
                    }
                    if (!issued) medtrumCallback?.onSendMessageError("Failed to write characteristic", true)
                }
            }
        }, WRITE_DELAY_MILLIS)
    }

    private val uartWriteChar: BluetoothGattCharacteristic
        get() = uartWrite ?: BluetoothGattCharacteristic(UUID.fromString(WRITE_UUID), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT, 0).also { uartWrite = it }

    private fun handleNotInitialized() {
        aapsLogger.error(LTag.PUMPBTCOMM, "BluetoothAdapter or Gatt not initialized")
        isConnecting = false
        isConnected = false
    }

    // --- Connection scan (auto-connects on SN match) ---

    // The manufacturer payload contains an id (4 bytes), a device type and a version.
    private fun ScanResult.pumpSerial(): Long? =
        scanRecord?.getManufacturerSpecificData(MANUFACTURER_ID)?.takeIf { it.size >= 6 }?.let { ManufacturerData(it).getDeviceSN() }

    private fun startFilteredScan(callback: ScanCallback): Boolean {
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val filters = listOf(ScanFilter.Builder().setDeviceName("MT").build())
        return try {
            val scanner = bluetoothAdapter?.bluetoothLeScanner ?: return false
            scanOwners[callback] = scanner
            scanner.startScan(filters, settings, callback)
            true
        } catch (_: IllegalStateException) {
            stopFilteredScan(callback)
            false // Bluetooth was turned off.
        } catch (_: SecurityException) {
            stopFilteredScan(callback)
            false // Permission was revoked between the permission check and startScan.
        }
    }

    private fun stopFilteredScan(callback: ScanCallback) {
        try {
            scanOwners.remove(callback)?.stopScan(callback)
        } catch (_: IllegalStateException) {
            // Bluetooth already stopped.
        } catch (_: SecurityException) {
            aapsLogger.warn(LTag.PUMPBTCOMM, "Permission lost while stopping a scan")
        }
    }

    // All callers and callbacks hold this transport's monitor. Android can deliver results after
    // stopScan, including an old match for a pump with the same serial after a new scan started.
    private fun startConnectionScan(deviceSN: Long): Boolean {
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                synchronized(this@MedtrumBleTransportImpl) {
                    if (connectionScanCallback !== this || !isConnecting || result.pumpSerial() != deviceSN) return
                    stopConnectionScan()
                    try {
                        if (hasPermission(Manifest.permission.BLUETOOTH_CONNECT) && hasPermission(Manifest.permission.BLUETOOTH_SCAN)) {
                            cachedDeviceAddress = result.device.address
                            if (connectGatt(result.device)) return
                        }
                    } catch (_: SecurityException) {
                        aapsLogger.warn(LTag.PUMPBTCOMM, "Permission lost after pump scan")
                    } catch (_: IllegalStateException) {
                        aapsLogger.warn(LTag.PUMPBTCOMM, "Adapter disabled after pump scan")
                    }
                    cachedDeviceAddress = null
                    isConnecting = false
                    medtrumCallback?.onDisconnected()
                }
            }

            override fun onScanFailed(errorCode: Int) {
                synchronized(this@MedtrumBleTransportImpl) {
                    if (connectionScanCallback !== this) return
                    stopConnectionScan()
                    isConnecting = false
                    aapsLogger.error(LTag.PUMPBTCOMM, "Connection scan failed: $errorCode")
                    medtrumCallback?.onDisconnected()
                }
            }
        }
        connectionScanCallback = callback
        if (startFilteredScan(callback)) return true
        connectionScanCallback = null
        return false
    }

    private fun stopConnectionScan() {
        val current = connectionScanCallback ?: return
        connectionScanCallback = null
        stopFilteredScan(current)
    }

    private fun hasPermission(permission: String): Boolean =
        ActivityCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    // --- BleAdapter ---

    private inner class MedtrumAdapterImpl : BleAdapter {

        override fun enable() = Unit

        override fun getDeviceName(address: String): String? {
            if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) return null
            return bluetoothAdapter?.getRemoteDevice(address)?.name
        }

        override fun isDeviceBonded(address: String): Boolean {
            if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) return false
            return bluetoothAdapter?.getRemoteDevice(address)?.bondState != BluetoothDevice.BOND_NONE
        }

        override fun createBond(address: String): Boolean {
            if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) return false
            return bluetoothAdapter?.getRemoteDevice(address)?.createBond() == true
        }

        override fun removeBond(address: String) {
            if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) return
            try {
                bluetoothAdapter?.bondedDevices?.firstOrNull { it.address == address }?.let {
                    it.javaClass.getMethod("removeBond").invoke(it)
                }
            } catch (e: Exception) {
                aapsLogger.error(LTag.PUMPBTCOMM, "Error removing bond", e)
            }
        }
    }

    // --- BleScanner (discovery — used by wizard BLE scan step) ---

    private inner class MedtrumScannerImpl : BleScanner {

        private var scanCallback: ScanCallback? = null
        private val _scannedDevices = MutableSharedFlow<ScannedDevice>(extraBufferCapacity = 10)
        override val scannedDevices: SharedFlow<ScannedDevice> = _scannedDevices

        @Synchronized
        override fun startScan() {
            if (scanCallback != null || !hasPermission(Manifest.permission.BLUETOOTH_SCAN)) return
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    synchronized(this@MedtrumScannerImpl) {
                        if (scanCallback !== this) return
                        if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT) || !hasPermission(Manifest.permission.BLUETOOTH_SCAN)) {
                            stopScan()
                            return
                        }
                        try {
                            val name = result.device?.name ?: return
                            val sn = result.pumpSerial()
                            if (sn == null && result.scanRecord?.getManufacturerSpecificData(MANUFACTURER_ID) != null) return
                            val displayName = if (sn != null && sn > 0) "MT-${sn.toString(16).uppercase()}" else name
                            _scannedDevices.tryEmit(ScannedDevice(displayName, result.device.address, result.scanRecord?.bytes))
                        } catch (_: SecurityException) {
                            stopScan()
                        }
                    }
                }

                override fun onScanFailed(errorCode: Int) {
                    synchronized(this@MedtrumScannerImpl) {
                        if (scanCallback !== this) return
                        stopScan()
                        aapsLogger.error(LTag.PUMPBTCOMM, "Discovery scan failed: $errorCode")
                    }
                }
            }
            scanCallback = callback
            if (!startFilteredScan(callback)) scanCallback = null
        }

        @Synchronized
        override fun stopScan() {
            val current = scanCallback ?: return
            scanCallback = null
            stopFilteredScan(current)
        }
    }

    // --- BleGatt ---

    private inner class MedtrumGattImpl : BleGatt {

        override fun connect(address: String): Boolean {
            if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) return false
            return openAddress(address)
        }

        override fun disconnect() {
            val owner = synchronized(this@MedtrumBleTransportImpl) {
                if (closing) return
                val link = bluetoothGatt ?: return
                closing = true
                link
            }
            try {
                owner.disconnect()
            } catch (_: SecurityException) {
                retireLink(owner)
            } catch (_: IllegalStateException) {
                retireLink(owner)
            }
        }

        override fun close() {
            synchronized(this@MedtrumBleTransportImpl) {
                val old = bluetoothGatt
                bluetoothGatt = null
                closing = false
                uartRead = null
                uartWrite = null
                writePackets = null
                readPacket = null
                isConnected = false
                isConnecting = false
                readyReported = false
                enabledDescriptors.clear()
                try { old?.close() } catch (_: SecurityException) { } catch (_: IllegalStateException) { }
                SystemClock.sleep(100)
            }
        }

        override fun discoverServices() {
            bluetoothGatt?.discoverServices()
        }

        override fun findCharacteristics(): Boolean = uartRead != null && uartWrite != null

        override fun enableNotifications() {
            // Handled internally via findCharacteristic() after services are discovered
        }

        override fun writeCharacteristic(data: ByteArray) {
            writeCharacteristicInternal(uartWriteChar, data)
        }
    }
}
