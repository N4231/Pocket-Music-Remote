package com.n4231.bluetoothlemusicremotecontroller.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import com.n4231.bluetoothlemusicremotecontroller.data.model.ArtworkControlDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.AudioOutputInfo
import com.n4231.bluetoothlemusicremotecontroller.data.model.BleCommand
import com.n4231.bluetoothlemusicremotecontroller.data.model.MediaMetadataDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.PlaybackQueueDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.PlaybackStateDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.QueuePacketAssembler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class ConnectionStatus {
    DISCONNECTED,
    SCANNING,
    PAIRING,
    CONNECTING,
    CONNECTED,
    RECONNECTING
}

data class ScannedBleDevice(
    val address: String,
    val name: String,
    val rssi: Int,
    val isBonded: Boolean
)

data class ControllerBleState(
    val connectionStatus: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val connectedDeviceAddress: String = "",
    val connectedDeviceName: String = "",
    val negotiatedMtu: Int = BleConstants.DEFAULT_MTU,
    val reconnectAttempt: Int = 0,
    val nextRetryDelaySec: Int = 0,
    val scannedDevices: List<ScannedBleDevice> = emptyList(),
    val osBondedAddresses: Set<String> = emptySet(),
    val canVerifyOsBondState: Boolean = false,
    val metadata: MediaMetadataDto = MediaMetadataDto(),
    val playbackState: PlaybackStateDto = PlaybackStateDto(),
    val audioOutput: AudioOutputInfo = AudioOutputInfo(),
    val playbackQueue: PlaybackQueueDto = PlaybackQueueDto(),
    val artworkBitmap: Bitmap? = null,
    val isArtworkLoading: Boolean = false,
    val artworkProgress: Float = 0f,
    val errorMessage: String? = null
)

/**
 * BLE Central (Scanner + Bonding + GATT Client + Artwork Reassembler) for the Controller role.
 */
class BleClientManager(
    private val context: Context
) {
    companion object {
        private const val TAG = "BleClientManager"
        private const val SCAN_TIMEOUT_MS = 20_000L
        private const val ARTWORK_RETRY_DEBOUNCE_MS = 3_000L
        private val RECONNECT_BACKOFF_MS = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val operationQueue = BleOperationQueue("BleClientQueue")
    private val artworkAssembler = ArtworkAssembler()
    private val queueAssembler = QueuePacketAssembler()

    private val _state = MutableStateFlow(ControllerBleState())
    val state: StateFlow<ControllerBleState> = _state.asStateFlow()

    private val gattLock = Any()
    private var bluetoothGatt: BluetoothGatt? = null

    private var activeScanner: BluetoothLeScanner? = null
    private var activeScanCallback: ScanCallback? = null
    private var scanTimeoutJob: Job? = null
    private val discoveredMap = ConcurrentHashMap<String, ScannedBleDevice>()

    private var bondReceiver: BroadcastReceiver? = null
    private var pendingBondAddress: String? = null

    @Volatile
    private var targetReconnectAddress: String = ""
    @Volatile
    private var targetReconnectName: String = ""
    @Volatile
    private var manualDisconnectRequested: Boolean = false
    @Volatile
    private var autoReconnectEnabled: Boolean = true

    private var reconnectJob: Job? = null
    private var handshakeJob: Job? = null
    private var artworkRetryJob: Job? = null
    private var postCommandSyncJob: Job? = null
    private var periodicSyncJob: Job? = null

    var onDeviceConnected: ((address: String, name: String) -> Unit)? = null

    fun setAutoReconnect(enabled: Boolean) {
        autoReconnectEnabled = enabled
        if (!enabled) {
            reconnectJob?.cancel()
            reconnectJob = null
            if (_state.value.connectionStatus == ConnectionStatus.RECONNECTING) {
                _state.update {
                    it.copy(
                        connectionStatus = ConnectionStatus.DISCONNECTED,
                        reconnectAttempt = 0,
                        nextRetryDelaySec = 0
                    )
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun refreshBondedDevices() {
        if (!BlePermissionHelper.hasConnectPermission(context) ||
            !BlePermissionHelper.isBluetoothEnabled(context)
        ) {
            _state.update {
                it.copy(
                    osBondedAddresses = emptySet(),
                    canVerifyOsBondState = false
                )
            }
            return
        }
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter
        val bondedAddresses = try {
            adapter?.bondedDevices
                ?.mapNotNull { it.address?.uppercase() }
                ?.toSet()
                .orEmpty()
        } catch (_: SecurityException) {
            emptySet()
        }
        _state.update {
            it.copy(
                osBondedAddresses = bondedAddresses,
                canVerifyOsBondState = adapter != null
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun startScan() {
        if (!BlePermissionHelper.isBluetoothEnabled(context)) {
            _state.update { it.copy(errorMessage = "Bluetooth をオンにしてください。") }
            return
        }
        if (!BlePermissionHelper.hasScanPermission(context)) {
            _state.update { it.copy(errorMessage = "スキャンに必要な権限が不足しています。") }
            return
        }

        stopScan()
        discoveredMap.clear()

        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter ?: return
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            _state.update { it.copy(errorMessage = "BLE スキャナーを取得できませんでした。") }
            return
        }

        activeScanner = scanner
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(BleConstants.SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handleScanResult(result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { handleScanResult(it) }
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "BLE scan failed: $errorCode")
                _state.update {
                    val fallbackStatus = if (bluetoothGatt != null) {
                        it.connectionStatus
                    } else {
                        ConnectionStatus.DISCONNECTED
                    }
                    it.copy(
                        connectionStatus = fallbackStatus,
                        errorMessage = "BLE スキャン失敗 (code=$errorCode)"
                    )
                }
            }
        }
        activeScanCallback = callback

        try {
            scanner.startScan(listOf(filter), settings, callback)
            _state.update {
                val nextStatus = if (it.connectionStatus == ConnectionStatus.CONNECTED) {
                    ConnectionStatus.CONNECTED
                } else {
                    ConnectionStatus.SCANNING
                }
                it.copy(
                    connectionStatus = nextStatus,
                    scannedDevices = emptyList(),
                    errorMessage = null
                )
            }
            scanTimeoutJob = scope.launch {
                delay(SCAN_TIMEOUT_MS)
                stopScan()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Exception starting BLE scan", e)
            _state.update { it.copy(errorMessage = "スキャン開始エラー: ${e.message}") }
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleScanResult(result: ScanResult) {
        if (!BlePermissionHelper.hasConnectPermission(context)) return
        val device = result.device ?: return

        // Show ONLY receivers that currently have Pairing Mode turned ON
        val mfgData = result.scanRecord?.getManufacturerSpecificData(BleConstants.MANUFACTURER_ID)
        val isPairingModeOn = mfgData != null &&
            mfgData.isNotEmpty() &&
            mfgData[0] == BleConstants.PAIRING_MODE_ON_BYTE
        if (!isPairingModeOn) return

        val name = try {
            device.name ?: result.scanRecord?.deviceName ?: "受信端末"
        } catch (_: SecurityException) {
            result.scanRecord?.deviceName ?: "受信端末"
        }
        val bonded = try {
            device.bondState == BluetoothDevice.BOND_BONDED
        } catch (_: SecurityException) {
            false
        }
        val entry = ScannedBleDevice(
            address = device.address,
            name = name,
            rssi = result.rssi,
            isBonded = bonded
        )
        discoveredMap[device.address] = entry
        val sorted = discoveredMap.values.sortedWith(
            compareByDescending<ScannedBleDevice> { it.isBonded }.thenByDescending { it.rssi }
        )
        _state.update { it.copy(scannedDevices = sorted) }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        scanTimeoutJob?.cancel()
        scanTimeoutJob = null
        val cb = activeScanCallback
        val scanner = activeScanner
        activeScanCallback = null
        activeScanner = null
        if (cb != null && scanner != null && BlePermissionHelper.hasScanPermission(context)) {
            try {
                scanner.stopScan(cb)
            } catch (_: Exception) {
            }
        }
        _state.update {
            if (it.connectionStatus == ConnectionStatus.SCANNING) {
                it.copy(connectionStatus = ConnectionStatus.DISCONNECTED)
            } else {
                it
            }
        }
    }

    /**
     * Initiates bonding (if requested and not yet bonded) and connects to the target BLE Peripheral.
     */
    @SuppressLint("MissingPermission")
    fun connectToDevice(
        address: String,
        displayNameHint: String = "",
        requestBondIfUnbonded: Boolean = false
    ) {
        if (address.isBlank() || !BluetoothAdapter.checkBluetoothAddress(address)) {
            _state.update { it.copy(errorMessage = "無効な Bluetooth アドレスです。") }
            return
        }
        if (!BlePermissionHelper.isBluetoothEnabled(context)) {
            _state.update { it.copy(errorMessage = "Bluetooth がオフになっています。") }
            return
        }
        if (!BlePermissionHelper.hasConnectPermission(context)) {
            _state.update { it.copy(errorMessage = "Bluetooth 接続権限がありません。") }
            return
        }

        stopScan()
        reconnectJob?.cancel()
        reconnectJob = null
        manualDisconnectRequested = false

        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter ?: return
        val device = try {
            adapter.getRemoteDevice(address)
        } catch (e: Exception) {
            Log.e(TAG, "getRemoteDevice failed", e)
            return
        }

        val resolvedName = try {
            device.name ?: displayNameHint.ifBlank { "受信端末" }
        } catch (_: SecurityException) {
            displayNameHint.ifBlank { "受信端末" }
        }

        targetReconnectAddress = address
        targetReconnectName = resolvedName

        val bondState = try {
            device.bondState
        } catch (_: SecurityException) {
            BluetoothDevice.BOND_NONE
        }

        if (requestBondIfUnbonded && bondState == BluetoothDevice.BOND_NONE) {
            registerBondStateReceiver(address)
            val bondStarted = try {
                device.createBond()
            } catch (e: Exception) {
                Log.w(TAG, "createBond failed, proceeding with direct GATT connect", e)
                false
            }
            if (bondStarted) {
                _state.update {
                    it.copy(
                        connectionStatus = ConnectionStatus.PAIRING,
                        connectedDeviceAddress = address,
                        connectedDeviceName = resolvedName,
                        errorMessage = null
                    )
                }
                return
            } else {
                unregisterBondStateReceiver()
            }
        }

        openGattConnectionInternal(device, resolvedName, isReconnect = false)
    }

    private fun registerBondStateReceiver(targetAddress: String) {
        unregisterBondStateReceiver()
        pendingBondAddress = targetAddress
        val receiver = object : BroadcastReceiver() {
            @SuppressLint("MissingPermission")
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
                val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
                if (device == null || device.address != pendingBondAddress) return

                val newBondState = intent.getIntExtra(
                    BluetoothDevice.EXTRA_BOND_STATE,
                    BluetoothDevice.BOND_NONE
                )
                when (newBondState) {
                    BluetoothDevice.BOND_BONDED -> {
                        unregisterBondStateReceiver()
                        val name = try {
                            device.name ?: targetReconnectName
                        } catch (_: SecurityException) {
                            targetReconnectName
                        }
                        openGattConnectionInternal(device, name, isReconnect = false)
                    }
                    BluetoothDevice.BOND_NONE -> {
                        val prevState = intent.getIntExtra(
                            BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE,
                            BluetoothDevice.BOND_NONE
                        )
                        if (prevState == BluetoothDevice.BOND_BONDING) {
                            unregisterBondStateReceiver()
                            // Fallback to direct BLE GATT connection even if classic bond dialog was skipped
                            openGattConnectionInternal(device, targetReconnectName, isReconnect = false)
                        }
                    }
                }
            }
        }
        bondReceiver = receiver
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    private fun unregisterBondStateReceiver() {
        pendingBondAddress = null
        val r = bondReceiver
        bondReceiver = null
        if (r != null) {
            try {
                context.unregisterReceiver(r)
            } catch (_: Exception) {
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openGattConnectionInternal(
        device: BluetoothDevice,
        resolvedName: String,
        isReconnect: Boolean
    ) {
        if (!BlePermissionHelper.hasConnectPermission(context)) return

        closeActiveGatt()

        _state.update {
            it.copy(
                connectionStatus = if (isReconnect) ConnectionStatus.RECONNECTING else ConnectionStatus.CONNECTING,
                connectedDeviceAddress = device.address,
                connectedDeviceName = resolvedName,
                errorMessage = null
            )
        }

        val newGatt = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            } else {
                device.connectGatt(context, false, gattCallback)
            }
        } catch (e: Exception) {
            Log.e(TAG, "connectGatt failed", e)
            null
        }

        if (newGatt == null) {
            if (!manualDisconnectRequested && autoReconnectEnabled) {
                scheduleExponentialBackoffReconnect()
            } else {
                _state.update {
                    it.copy(
                        connectionStatus = ConnectionStatus.DISCONNECTED,
                        errorMessage = "GATT 接続を開始できませんでした。"
                    )
                }
            }
            return
        }

        synchronized(gattLock) {
            bluetoothGatt = newGatt
        }
    }

    /**
     * Explicitly closes BluetoothGatt and clears pending operations to prevent leaking
     * Android's 32-client GATT handle pool.
     */
    @SuppressLint("MissingPermission")
    private fun closeActiveGatt() {
        handshakeJob?.cancel()
        handshakeJob = null
        artworkRetryJob?.cancel()
        artworkRetryJob = null
        postCommandSyncJob?.cancel()
        postCommandSyncJob = null
        periodicSyncJob?.cancel()
        periodicSyncJob = null
        operationQueue.clearAll()

        val oldGatt: BluetoothGatt?
        synchronized(gattLock) {
            oldGatt = bluetoothGatt
            bluetoothGatt = null
        }

        if (oldGatt != null && BlePermissionHelper.hasConnectPermission(context)) {
            try {
                oldGatt.disconnect()
            } catch (_: Exception) {
            }
            try {
                oldGatt.close()
            } catch (e: Exception) {
                Log.w(TAG, "Error closing BluetoothGatt", e)
            }
        }
    }

    /**
     * Disconnects intentionally (user action or role switch) without triggering auto-reconnect.
     */
    fun disconnectAndReset(keepMetadataCache: Boolean = false) {
        manualDisconnectRequested = true
        targetReconnectAddress = ""
        reconnectJob?.cancel()
        reconnectJob = null
        stopScan()
        unregisterBondStateReceiver()
        closeActiveGatt()
        artworkAssembler.resetSession()
        queueAssembler.reset()

        _state.update { current ->
            if (keepMetadataCache) {
                current.copy(
                    connectionStatus = ConnectionStatus.DISCONNECTED,
                    reconnectAttempt = 0,
                    nextRetryDelaySec = 0,
                    isArtworkLoading = false
                )
            } else {
                ControllerBleState(
                    scannedDevices = current.scannedDevices,
                    osBondedAddresses = current.osBondedAddresses,
                    canVerifyOsBondState = current.canVerifyOsBondState
                )
            }
        }
    }

    /**
     * Forces a clean disconnect -> close -> immediate reconnect to guarantee full GATT
     * re-synchronization (MTU, CCCD, metadata, playback state, audio output, artwork, queue).
     */
    @SuppressLint("MissingPermission")
    fun forceReconnectAndSync() {
        val address = _state.value.connectedDeviceAddress.ifBlank { targetReconnectAddress }
        val name = _state.value.connectedDeviceName.ifBlank { targetReconnectName }
        if (address.isBlank() ||
            !BlePermissionHelper.isBluetoothEnabled(context) ||
            !BlePermissionHelper.hasConnectPermission(context)
        ) {
            return
        }
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val device = try {
            btManager?.adapter?.getRemoteDevice(address)
        } catch (_: Exception) {
            null
        } ?: return

        manualDisconnectRequested = false
        reconnectJob?.cancel()
        reconnectJob = null
        artworkAssembler.resetSession()
        queueAssembler.reset()

        scope.launch {
            closeActiveGatt()
            delay(200L)
            if (!manualDisconnectRequested) {
                openGattConnectionInternal(device, name, isReconnect = false)
            }
        }
    }

    /**
     * Sends a high-priority command (preempting any ongoing artwork chunk stream).
     */
    @SuppressLint("MissingPermission")
    fun sendCommand(command: BleCommand) {
        if (!BlePermissionHelper.hasConnectPermission(context)) return
        val payload = BleConstants.json.encodeToString(BleCommand.serializer(), command)
            .toByteArray(Charsets.UTF_8)

        operationQueue.launchHighPriority("cmd:${command.cmd}", timeoutMs = 1200L) {
            val gatt = synchronized(gattLock) { bluetoothGatt } ?: return@launchHighPriority false
            val service = gatt.getService(BleConstants.SERVICE_UUID) ?: return@launchHighPriority false
            val characteristic = service.getCharacteristic(BleConstants.CHAR_COMMAND_UUID)
                ?: return@launchHighPriority false

            writeCharacteristicCompat(
                gatt = gatt,
                characteristic = characteristic,
                payload = payload,
                writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            )
        }

        schedulePostCommandVerificationRead(command.cmd)
    }

    /**
     * After any user control button is pressed, actively reads the authoritative GATT
     * PlaybackState (and Metadata when changing tracks) after 350ms so UI never goes stale
     * even if a BLE Notify packet was dropped during rapid state transitions.
     */
    @SuppressLint("MissingPermission")
    private fun schedulePostCommandVerificationRead(cmd: String) {
        if (cmd == BleCommand.REFRESH_ALL ||
            cmd == BleCommand.REQUEST_QUEUE ||
            cmd == BleCommand.HELLO_CONTROLLER
        ) {
            return
        }

        val needsMetadata = cmd in setOf(
            BleCommand.NEXT,
            BleCommand.PREV,
            BleCommand.SKIP_TO_QUEUE_ITEM,
            BleCommand.PLAY_PAUSE,
            BleCommand.PLAY
        )

        postCommandSyncJob?.cancel()
        postCommandSyncJob = scope.launch {
            delay(380L)
            if (_state.value.connectionStatus != ConnectionStatus.CONNECTED) return@launch
            if (!BlePermissionHelper.hasConnectPermission(context)) return@launch

            val gatt = synchronized(gattLock) { bluetoothGatt } ?: return@launch
            val service = gatt.getService(BleConstants.SERVICE_UUID) ?: return@launch

            if (needsMetadata) {
                service.getCharacteristic(BleConstants.CHAR_METADATA_UUID)?.let { metaChar ->
                    operationQueue.enqueueHighPriority("verifyMeta", timeoutMs = 1200L) {
                        try {
                            gatt.readCharacteristic(metaChar)
                        } catch (_: Exception) {
                            false
                        }
                    }
                }
            }

            service.getCharacteristic(BleConstants.CHAR_PLAYBACK_STATE_UUID)?.let { pbChar ->
                operationQueue.enqueueHighPriority("verifyPlayback", timeoutMs = 1200L) {
                    try {
                        gatt.readCharacteristic(pbChar)
                    } catch (_: Exception) {
                        false
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun requestArtwork(trackId: String) {
        if (trackId.isBlank() || !BlePermissionHelper.hasConnectPermission(context)) return
        val dto = ArtworkControlDto(
            action = ArtworkControlDto.ACTION_REQUEST_ARTWORK,
            trackId = trackId
        )
        val payload = BleConstants.json.encodeToString(ArtworkControlDto.serializer(), dto)
            .toByteArray(Charsets.UTF_8)

        operationQueue.launchHighPriority("requestArtwork") {
            val gatt = synchronized(gattLock) { bluetoothGatt } ?: return@launchHighPriority false
            val service = gatt.getService(BleConstants.SERVICE_UUID) ?: return@launchHighPriority false
            val characteristic = service.getCharacteristic(BleConstants.CHAR_ARTWORK_CONTROL_UUID)
                ?: return@launchHighPriority false

            writeCharacteristicCompat(
                gatt = gatt,
                characteristic = characteristic,
                payload = payload,
                writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeCharacteristicCompat(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray,
        writeType: Int
    ): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val res = gatt.writeCharacteristic(characteristic, payload, writeType)
                res == BluetoothStatusCodes.SUCCESS
            } else {
                characteristic.writeType = writeType
                @Suppress("DEPRECATION")
                characteristic.value = payload
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(characteristic)
            }
        } catch (e: Exception) {
            Log.w(TAG, "writeCharacteristicCompat failed", e)
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeDescriptorCompat(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        payload: ByteArray
    ): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val res = gatt.writeDescriptor(descriptor, payload)
                res == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = payload
                @Suppress("DEPRECATION")
                gatt.writeDescriptor(descriptor)
            }
        } catch (e: Exception) {
            Log.w(TAG, "writeDescriptorCompat failed", e)
            false
        }
    }

    /**
     * Exponential backoff reconnection: 1s, 2s, 4s, 8s, max 15s (Spec Section 9 #2).
     */
    private fun scheduleExponentialBackoffReconnect() {
        val address = targetReconnectAddress
        if (manualDisconnectRequested || !autoReconnectEnabled || address.isBlank()) {
            _state.update {
                it.copy(
                    connectionStatus = ConnectionStatus.DISCONNECTED,
                    reconnectAttempt = 0,
                    nextRetryDelaySec = 0
                )
            }
            return
        }

        if (reconnectJob?.isActive == true) return

        reconnectJob = scope.launch {
            val currentAttempt = _state.value.reconnectAttempt
            val backoffIndex = currentAttempt.coerceAtMost(RECONNECT_BACKOFF_MS.lastIndex)
            val delayMs = RECONNECT_BACKOFF_MS[backoffIndex]
            val nextAttempt = currentAttempt + 1

            _state.update {
                it.copy(
                    connectionStatus = ConnectionStatus.RECONNECTING,
                    reconnectAttempt = nextAttempt,
                    nextRetryDelaySec = (delayMs / 1000L).toInt(),
                    isArtworkLoading = false
                )
            }

            delay(delayMs)

            if (manualDisconnectRequested || !autoReconnectEnabled || targetReconnectAddress.isBlank()) {
                return@launch
            }
            if (!BlePermissionHelper.isBluetoothEnabled(context) ||
                !BlePermissionHelper.hasConnectPermission(context)
            ) {
                _state.update {
                    it.copy(
                        connectionStatus = ConnectionStatus.DISCONNECTED,
                        reconnectAttempt = 0,
                        nextRetryDelaySec = 0,
                        errorMessage = "再接続を中断しました（Bluetooth または権限を確認してください）。"
                    )
                }
                return@launch
            }

            val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val device = try {
                btManager?.adapter?.getRemoteDevice(address)
            } catch (_: Exception) {
                null
            }
            if (device != null) {
                reconnectJob = null
                openGattConnectionInternal(device, targetReconnectName, isReconnect = true)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun runPostConnectHandshake(gatt: BluetoothGatt) {
        handshakeJob?.cancel()
        handshakeJob = scope.launch {
            if (!BlePermissionHelper.hasConnectPermission(context)) return@launch

            // 1. Request MTU 512
            operationQueue.enqueueHighPriority("requestMtu", timeoutMs = 2000L) {
                try {
                    gatt.requestMtu(BleConstants.TARGET_MTU)
                } catch (_: Exception) {
                    false
                }
            }

            // 2. Discover GATT Services
            val servicesDiscovered = operationQueue.enqueueHighPriority(
                "discoverServices",
                timeoutMs = 4000L
            ) {
                try {
                    gatt.discoverServices()
                } catch (_: Exception) {
                    false
                }
            }

            if (!servicesDiscovered) {
                Log.w(TAG, "Service discovery did not complete cleanly")
                return@launch
            }

            val service = gatt.getService(BleConstants.SERVICE_UUID)
            if (service == null) {
                Log.w(TAG, "Remote Service UUID not found on peripheral")
                _state.update {
                    it.copy(errorMessage = "接続先端末で受信サービスが見つかりませんでした（受信モードが有効か確認してください）。")
                }
                return@launch
            }

            // 3. Sequentially enable CCCD notifications on all Notify characteristics
            val notifyUuids = listOf(
                BleConstants.CHAR_METADATA_UUID,
                BleConstants.CHAR_PLAYBACK_STATE_UUID,
                BleConstants.CHAR_AUDIO_OUTPUT_UUID,
                BleConstants.CHAR_ARTWORK_CHUNK_UUID,
                BleConstants.CHAR_PLAYBACK_QUEUE_UUID
            )

            for (uuid in notifyUuids) {
                val characteristic = service.getCharacteristic(uuid) ?: continue
                try {
                    gatt.setCharacteristicNotification(characteristic, true)
                } catch (e: Exception) {
                    Log.w(TAG, "setCharacteristicNotification failed for $uuid", e)
                }
                val cccd = characteristic.getDescriptor(BleConstants.CCCD_UUID) ?: continue
                operationQueue.enqueueHighPriority("enableCccd:${uuid.toString().take(8)}") {
                    writeDescriptorCompat(
                        gatt = gatt,
                        descriptor = cccd,
                        payload = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    )
                }
            }

            // 4. Identify ourselves explicitly as a Controller to the Receiver (filters out earbuds/receivers!)
            sendCommand(BleCommand(cmd = BleCommand.HELLO_CONTROLLER, mode = "CONTROLLER"))

            // 5. Read initial snapshots & trigger refresh_all
            val initialReadUuids = listOf(
                BleConstants.CHAR_METADATA_UUID,
                BleConstants.CHAR_PLAYBACK_STATE_UUID,
                BleConstants.CHAR_AUDIO_OUTPUT_UUID
            )
            for (uuid in initialReadUuids) {
                val characteristic = service.getCharacteristic(uuid) ?: continue
                operationQueue.enqueueHighPriority("readInit:${uuid.toString().take(8)}") {
                    try {
                        gatt.readCharacteristic(characteristic)
                    } catch (_: Exception) {
                        false
                    }
                }
            }

            sendCommand(BleCommand(cmd = BleCommand.REFRESH_ALL))

            // 6. Start lightweight 3-second periodic sync loop while connected
            startPeriodicSyncLoop()
        }
    }

    /**
     * Lightweight 3-second periodic check while connected:
     * Reads PlaybackState (play/pause, seconds, volume, shuffle/repeat) and Metadata (track info).
     * Reads AudioOutput (headphone & phone battery, output device) every 3rd cycle (~9s) or immediately
     * whenever trackId / playback state changes.
     */
    @SuppressLint("MissingPermission")
    private fun startPeriodicSyncLoop() {
        periodicSyncJob?.cancel()
        periodicSyncJob = scope.launch {
            var tick = 0
            var lastKnownTrackId = _state.value.metadata.trackId
            var lastKnownPlayState = _state.value.playbackState.state

            while (true) {
                delay(3_000L)
                if (_state.value.connectionStatus != ConnectionStatus.CONNECTED) break
                if (!BlePermissionHelper.hasConnectPermission(context)) break

                val gatt = synchronized(gattLock) { bluetoothGatt } ?: break
                val service = gatt.getService(BleConstants.SERVICE_UUID) ?: continue

                service.getCharacteristic(BleConstants.CHAR_PLAYBACK_STATE_UUID)?.let { pbChar ->
                    operationQueue.enqueueLowPriority("pollPlayback", timeoutMs = 1000L) {
                        try {
                            gatt.readCharacteristic(pbChar)
                        } catch (_: Exception) {
                            false
                        }
                    }
                }

                service.getCharacteristic(BleConstants.CHAR_METADATA_UUID)?.let { metaChar ->
                    operationQueue.enqueueLowPriority("pollMeta", timeoutMs = 1000L) {
                        try {
                            gatt.readCharacteristic(metaChar)
                        } catch (_: Exception) {
                            false
                        }
                    }
                }

                val currentTrackId = _state.value.metadata.trackId
                val currentPlayState = _state.value.playbackState.state
                val importantChanged = currentTrackId != lastKnownTrackId ||
                    currentPlayState != lastKnownPlayState
                lastKnownTrackId = currentTrackId
                lastKnownPlayState = currentPlayState

                tick++
                if (importantChanged || tick % 3 == 0) {
                    service.getCharacteristic(BleConstants.CHAR_AUDIO_OUTPUT_UUID)?.let { audioChar ->
                        operationQueue.enqueueLowPriority("pollAudio", timeoutMs = 1000L) {
                            try {
                                gatt.readCharacteristic(audioChar)
                            } catch (_: Exception) {
                                false
                            }
                        }
                    }
                }
            }
        }
    }

    private fun handleCharacteristicPayload(uuid: UUID, bytes: ByteArray) {
        if (bytes.isEmpty()) return

        when (uuid) {
            BleConstants.CHAR_METADATA_UUID -> {
                val jsonStr = bytes.toString(Charsets.UTF_8)
                val dto = try {
                    BleConstants.json.decodeFromString<MediaMetadataDto>(jsonStr)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed decoding MediaMetadataDto: $jsonStr", e)
                    return
                }
                val cachedArt = artworkAssembler.prepareForTrack(dto.trackId)
                val shouldLoadArt = dto.hasArtwork && dto.trackId.isNotBlank() && cachedArt == null

                _state.update {
                    it.copy(
                        metadata = dto,
                        artworkBitmap = cachedArt,
                        isArtworkLoading = shouldLoadArt,
                        artworkProgress = if (cachedArt != null) 1f else 0f
                    )
                }

                artworkRetryJob?.cancel()
                if (shouldLoadArt) {
                    scheduleDebouncedArtworkRecovery(dto.trackId)
                }
            }

            BleConstants.CHAR_PLAYBACK_STATE_UUID -> {
                val jsonStr = bytes.toString(Charsets.UTF_8)
                val dto = try {
                    BleConstants.json.decodeFromString<PlaybackStateDto>(jsonStr)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed decoding PlaybackStateDto: $jsonStr", e)
                    return
                }
                _state.update { it.copy(playbackState = dto) }
            }

            BleConstants.CHAR_AUDIO_OUTPUT_UUID -> {
                val jsonStr = bytes.toString(Charsets.UTF_8)
                val dto = try {
                    BleConstants.json.decodeFromString<AudioOutputInfo>(jsonStr)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed decoding AudioOutputInfo: $jsonStr", e)
                    return
                }
                _state.update { it.copy(audioOutput = dto) }
            }

            BleConstants.CHAR_PLAYBACK_QUEUE_UUID -> {
                val completeJsonBytes = queueAssembler.onPacket(bytes) ?: return
                val jsonStr = completeJsonBytes.toString(Charsets.UTF_8)
                val dto = try {
                    BleConstants.json.decodeFromString<PlaybackQueueDto>(jsonStr)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed decoding PlaybackQueueDto", e)
                    return
                }
                _state.update { it.copy(playbackQueue = dto) }
            }

            BleConstants.CHAR_ARTWORK_CHUNK_UUID -> {
                when (val result = artworkAssembler.onChunkReceived(bytes)) {
                    is ArtworkChunkResult.Completed -> {
                        artworkRetryJob?.cancel()
                        artworkRetryJob = null
                        _state.update { current ->
                            if (result.trackId.isBlank() || current.metadata.trackId == result.trackId) {
                                current.copy(
                                    artworkBitmap = result.bitmap,
                                    isArtworkLoading = false,
                                    artworkProgress = 1f
                                )
                            } else {
                                current
                            }
                        }
                    }
                    is ArtworkChunkResult.InProgress -> {
                        val frac = if (result.totalChunks > 0) {
                            result.receivedCount.toFloat() / result.totalChunks.toFloat()
                        } else {
                            0f
                        }
                        _state.update {
                            it.copy(
                                isArtworkLoading = true,
                                artworkProgress = frac
                            )
                        }
                        // Spec 5.4: 3-second debounced re-request if totalChunks reached with missing packets
                        // or transfer stalls mid-stream
                        scheduleDebouncedArtworkRecovery(_state.value.metadata.trackId)
                    }
                    is ArtworkChunkResult.MissingChunks -> {
                        scheduleDebouncedArtworkRecovery(result.trackId)
                    }
                    ArtworkChunkResult.Ignored -> Unit
                }
            }
        }
    }

    private fun scheduleDebouncedArtworkRecovery(trackId: String) {
        if (trackId.isBlank()) return
        artworkRetryJob?.cancel()
        artworkRetryJob = scope.launch {
            delay(ARTWORK_RETRY_DEBOUNCE_MS)
            val current = _state.value
            if (current.connectionStatus == ConnectionStatus.CONNECTED &&
                current.metadata.trackId == trackId &&
                current.metadata.hasArtwork &&
                current.artworkBitmap == null
            ) {
                artworkAssembler.resetSession()
                requestArtwork(trackId)
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    val addr = gatt.device.address
                    val name = if (BlePermissionHelper.hasConnectPermission(context)) {
                        try {
                            gatt.device.name ?: targetReconnectName.ifBlank { "受信端末" }
                        } catch (_: SecurityException) {
                            targetReconnectName.ifBlank { "受信端末" }
                        }
                    } else {
                        targetReconnectName.ifBlank { "受信端末" }
                    }
                    targetReconnectAddress = addr
                    targetReconnectName = name

                    _state.update {
                        it.copy(
                            connectionStatus = ConnectionStatus.CONNECTED,
                            connectedDeviceAddress = addr,
                            connectedDeviceName = name,
                            reconnectAttempt = 0,
                            nextRetryDelaySec = 0,
                            errorMessage = null
                        )
                    }
                    onDeviceConnected?.invoke(addr, name)
                    runPostConnectHandshake(gatt)
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    // Always close BluetoothGatt immediately on disconnect to prevent handle leak!
                    synchronized(gattLock) {
                        if (bluetoothGatt === gatt) {
                            bluetoothGatt = null
                        }
                    }
                    handshakeJob?.cancel()
                    artworkRetryJob?.cancel()
                    operationQueue.clearAll()
                    if (BlePermissionHelper.hasConnectPermission(context)) {
                        try {
                            gatt.close()
                        } catch (_: Exception) {
                        }
                    }

                    if (!manualDisconnectRequested &&
                        autoReconnectEnabled &&
                        targetReconnectAddress.isNotBlank()
                    ) {
                        scheduleExponentialBackoffReconnect()
                    } else {
                        _state.update {
                            it.copy(
                                connectionStatus = ConnectionStatus.DISCONNECTED,
                                reconnectAttempt = 0,
                                nextRetryDelaySec = 0,
                                isArtworkLoading = false
                            )
                        }
                    }
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                _state.update { it.copy(negotiatedMtu = mtu) }
            }
            operationQueue.onOperationCallback(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            operationQueue.onOperationCallback(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            operationQueue.onOperationCallback(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            operationQueue.onOperationCallback(status == BluetoothGatt.GATT_SUCCESS)
        }

        // API 33+ callback
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                handleCharacteristicPayload(characteristic.uuid, value)
            }
            operationQueue.onOperationCallback(status == BluetoothGatt.GATT_SUCCESS)
        }

        // API 21..32 callback
        @Suppress("DEPRECATION")
        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    val bytes = characteristic.value ?: ByteArray(0)
                    handleCharacteristicPayload(characteristic.uuid, bytes)
                }
                operationQueue.onOperationCallback(status == BluetoothGatt.GATT_SUCCESS)
            }
        }

        // API 33+ callback
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleCharacteristicPayload(characteristic.uuid, value)
        }

        // API 21..32 callback
        @Suppress("DEPRECATION")
        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                val bytes = characteristic.value ?: ByteArray(0)
                handleCharacteristicPayload(characteristic.uuid, bytes)
            }
        }
    }
}
