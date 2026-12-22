package com.n4231.bluetoothlemusicremotecontroller.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import com.n4231.bluetoothlemusicremotecontroller.data.model.ArtworkControlDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.AudioOutputInfo
import com.n4231.bluetoothlemusicremotecontroller.data.model.BleCommand
import com.n4231.bluetoothlemusicremotecontroller.data.model.MediaMetadataDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.PlaybackQueueDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.PlaybackStateDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.QueuePacketCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class ConnectedControllerInfo(
    val address: String,
    val name: String,
    val mtu: Int = BleConstants.DEFAULT_MTU
)

data class ReceiverBleState(
    val isRunning: Boolean = false,
    val isAdvertising: Boolean = false,
    val isPairingMode: Boolean = false,
    val pairingRemainingSeconds: Int = 0,
    val peripheralSupport: PeripheralSupportStatus = PeripheralSupportStatus.SUPPORTED,
    val localBluetoothName: String = "",
    val connectedControllers: List<ConnectedControllerInfo> = emptyList(),
    val errorMessage: String? = null
)

/**
 * BLE Peripheral (Advertiser + GATT Server) for the Receiver role.
 */
class BleServerManager(
    private val context: Context
) {
    companion object {
        private const val TAG = "BleServerManager"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val operationQueue = BleOperationQueue("BleServerQueue")

    private val _state = MutableStateFlow(
        ReceiverBleState(peripheralSupport = BlePermissionHelper.checkPeripheralSupport(context))
    )
    val state: StateFlow<ReceiverBleState> = _state.asStateFlow()

    private var gattServer: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var activeAdvertiseCallback: AdvertiseCallback? = null

    private val connectedDevices = ConcurrentHashMap<String, BluetoothDevice>()
    private val verifiedControllerAddresses: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap())
    private val deviceMtus = ConcurrentHashMap<String, Int>()
    private val subscribedCharacteristics = ConcurrentHashMap<String, MutableSet<UUID>>()

    @Volatile
    private var latestMetadata: MediaMetadataDto = MediaMetadataDto()
    @Volatile
    private var latestPlaybackState: PlaybackStateDto = PlaybackStateDto()
    @Volatile
    private var latestAudioOutput: AudioOutputInfo = AudioOutputInfo()
    @Volatile
    private var latestPlaybackQueue: PlaybackQueueDto = PlaybackQueueDto()
    @Volatile
    private var latestArtworkTrackId: String = ""
    @Volatile
    private var latestEncodedArtwork: ByteArray = ByteArray(0)

    private val artworkSeqCounter = AtomicInteger(1)
    private val queueSeqCounter = AtomicInteger(1)
    private var activeArtworkTransferJob: Job? = null
    private var activeQueueTransferJob: Job? = null
    private var pairingModeTimerJob: Job? = null
    private var metadataDebounceJob: Job? = null
    private var playbackDebounceJob: Job? = null
    private var audioOutputDebounceJob: Job? = null

    var onCommandReceived: ((BleCommand) -> Unit)? = null
    var onBeforeReadSnapshot: (() -> Unit)? = null

    fun setPairingMode(enabled: Boolean) {
        pairingModeTimerJob?.cancel()
        pairingModeTimerJob = null

        if (!enabled) {
            _state.update { it.copy(isPairingMode = false, pairingRemainingSeconds = 0) }
            if (_state.value.isRunning) {
                startAdvertisingInternal()
            }
            return
        }

        if (!_state.value.isRunning) {
            if (!startServer()) return
        }

        _state.update {
            it.copy(
                isPairingMode = true,
                pairingRemainingSeconds = BleConstants.PAIRING_MODE_DURATION_SEC
            )
        }
        startAdvertisingInternal()

        pairingModeTimerJob = scope.launch {
            var remaining = BleConstants.PAIRING_MODE_DURATION_SEC
            while (isActive && remaining > 0) {
                delay(1000L)
                remaining--
                _state.update { it.copy(pairingRemainingSeconds = remaining) }
            }
            if (isActive) {
                setPairingMode(false)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun startServer(): Boolean {
        val support = BlePermissionHelper.checkPeripheralSupport(context)
        if (support == PeripheralSupportStatus.UNSUPPORTED) {
            _state.update {
                it.copy(
                    isRunning = false,
                    isAdvertising = false,
                    peripheralSupport = PeripheralSupportStatus.UNSUPPORTED,
                    errorMessage = "この端末は BLE Peripheral（アドバタイズ）モードに非対応です。リモコン側専用としてご利用ください。"
                )
            }
            return false
        }
        if (support == PeripheralSupportStatus.BLUETOOTH_DISABLED) {
            _state.update {
                it.copy(
                    isRunning = false,
                    isAdvertising = false,
                    peripheralSupport = PeripheralSupportStatus.BLUETOOTH_DISABLED,
                    errorMessage = "Bluetooth がオフになっています。"
                )
            }
            return false
        }
        if (!BlePermissionHelper.hasAdvertisePermission(context) ||
            !BlePermissionHelper.hasConnectPermission(context)
        ) {
            _state.update {
                it.copy(
                    isRunning = false,
                    isAdvertising = false,
                    peripheralSupport = support,
                    errorMessage = "Bluetooth 権限が許可されていません。"
                )
            }
            return false
        }

        if (gattServer != null && _state.value.isRunning) {
            if (!_state.value.isAdvertising) {
                startAdvertisingInternal()
            }
            return true
        }

        stopServer()

        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: return false
        val btAdapter = btManager.adapter ?: return false

        val localName = try {
            btAdapter.name ?: Build.MODEL ?: "受信端末"
        } catch (_: SecurityException) {
            Build.MODEL ?: "受信端末"
        }

        val openedServer = try {
            btManager.openGattServer(context, gattServerCallback)
        } catch (se: SecurityException) {
            Log.e(TAG, "SecurityException opening GATT server", se)
            null
        }

        if (openedServer == null) {
            _state.update {
                it.copy(
                    isRunning = false,
                    isAdvertising = false,
                    errorMessage = "GATT サーバーの起動に失敗しました。"
                )
            }
            return false
        }

        gattServer = openedServer
        val service = buildPocketTuneService()
        val added = try {
            openedServer.addService(service)
        } catch (e: Exception) {
            Log.e(TAG, "Failed adding GATT service", e)
            false
        }

        _state.update {
            it.copy(
                isRunning = added,
                peripheralSupport = PeripheralSupportStatus.SUPPORTED,
                localBluetoothName = localName,
                errorMessage = if (added) null else "GATT サービスの登録に失敗しました。"
            )
        }

        if (added) {
            startAdvertisingInternal(btAdapter)
        }
        return added
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertisingInternal(adapterOverride: BluetoothAdapter? = null) {
        if (!BlePermissionHelper.hasAdvertisePermission(context)) return
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = adapterOverride ?: btManager?.adapter ?: return
        val leAdvertiser = try {
            adapter.bluetoothLeAdvertiser
        } catch (_: Exception) {
            null
        }
        if (leAdvertiser == null) {
            _state.update {
                it.copy(
                    isAdvertising = false,
                    peripheralSupport = PeripheralSupportStatus.UNSUPPORTED,
                    errorMessage = "この端末は BLE アドバタイズに非対応です。"
                )
            }
            return
        }

        stopAdvertisingInternal()
        advertiser = leAdvertiser

        val pairingEnabled = _state.value.isPairingMode
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(
                if (pairingEnabled) {
                    AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY
                } else {
                    AdvertiseSettings.ADVERTISE_MODE_BALANCED
                }
            )
            .setConnectable(true)
            .setTimeout(0)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .build()

        // Primary packet: 3B flags + 18B Service UUID + 5B Manufacturer pairing flag = 26B (<= 31B)
        // Scan response includes device name ONLY while Pairing Mode is ON!
        val pairingByte = if (pairingEnabled) {
            BleConstants.PAIRING_MODE_ON_BYTE
        } else {
            BleConstants.PAIRING_MODE_OFF_BYTE
        }
        val advertiseData = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(ParcelUuid(BleConstants.SERVICE_UUID))
            .addManufacturerData(BleConstants.MANUFACTURER_ID, byteArrayOf(pairingByte))
            .build()

        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(pairingEnabled)
            .build()

        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                _state.update {
                    it.copy(isAdvertising = true, errorMessage = null)
                }
            }

            override fun onStartFailure(errorCode: Int) {
                if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) {
                    _state.update { it.copy(isAdvertising = true, errorMessage = null) }
                    return
                }
                Log.w(TAG, "BLE Advertise start failed: $errorCode")
                _state.update {
                    it.copy(
                        isAdvertising = false,
                        errorMessage = "BLE アドバタイズ開始エラー (code=$errorCode)"
                    )
                }
            }
        }
        activeAdvertiseCallback = callback

        try {
            leAdvertiser.startAdvertising(settings, advertiseData, scanResponse, callback)
        } catch (e: Exception) {
            Log.e(TAG, "Exception starting BLE advertising", e)
            _state.update {
                it.copy(isAdvertising = false, errorMessage = "アドバタイズ開始例外: ${e.message}")
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopAdvertisingInternal() {
        val cb = activeAdvertiseCallback
        val adv = advertiser
        activeAdvertiseCallback = null
        advertiser = null
        if (cb != null && adv != null && BlePermissionHelper.hasAdvertisePermission(context)) {
            try {
                adv.stopAdvertising(cb)
            } catch (_: Exception) {
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun stopServer() {
        activeArtworkTransferJob?.cancel()
        activeArtworkTransferJob = null
        activeQueueTransferJob?.cancel()
        activeQueueTransferJob = null
        pairingModeTimerJob?.cancel()
        pairingModeTimerJob = null
        metadataDebounceJob?.cancel()
        metadataDebounceJob = null
        playbackDebounceJob?.cancel()
        playbackDebounceJob = null
        audioOutputDebounceJob?.cancel()
        audioOutputDebounceJob = null
        operationQueue.clearAll()

        stopAdvertisingInternal()

        val server = gattServer
        gattServer = null
        if (server != null && BlePermissionHelper.hasConnectPermission(context)) {
            try {
                for (device in connectedDevices.values) {
                    try {
                        server.cancelConnection(device)
                    } catch (_: Exception) {
                    }
                }
                server.clearServices()
                server.close()
            } catch (e: Exception) {
                Log.w(TAG, "Error closing GATT server", e)
            }
        }

        connectedDevices.clear()
        verifiedControllerAddresses.clear()
        deviceMtus.clear()
        subscribedCharacteristics.clear()

        _state.update {
            it.copy(
                isRunning = false,
                isAdvertising = false,
                isPairingMode = false,
                pairingRemainingSeconds = 0,
                connectedControllers = emptyList(),
                peripheralSupport = BlePermissionHelper.checkPeripheralSupport(context)
            )
        }
    }

    fun updateMetadataAndArtwork(metadata: MediaMetadataDto, artworkBitmap: Bitmap?) {
        val trackChanged = metadata.trackId != latestMetadata.trackId
        latestMetadata = metadata

        if (trackChanged) {
            activeArtworkTransferJob?.cancel()
            operationQueue.cancelPendingLowPriority()
        }

        // Notify latest metadata immediately (coalesced over 60ms burst)
        scheduleCoalescedMetadataBroadcast()

        if (artworkBitmap != null && metadata.hasArtwork && metadata.trackId.isNotBlank()) {
            if (trackChanged || latestArtworkTrackId != metadata.trackId || latestEncodedArtwork.isEmpty()) {
                val targetTrackId = metadata.trackId
                scope.launch {
                    val encoded = try {
                        ArtworkCodec.encodeBitmap(artworkBitmap)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed encoding artwork bitmap", e)
                        ByteArray(0)
                    }
                    if (latestMetadata.trackId == targetTrackId) {
                        latestEncodedArtwork = encoded
                        latestArtworkTrackId = targetTrackId
                        if (encoded.isNotEmpty()) {
                            streamArtworkToSubscribers(targetTrackId, encoded)
                        }
                    }
                }
            }
        } else {
            latestEncodedArtwork = ByteArray(0)
            latestArtworkTrackId = metadata.trackId
        }
    }

    fun updatePlaybackState(playbackState: PlaybackStateDto) {
        latestPlaybackState = playbackState
        scheduleCoalescedPlaybackBroadcast()
    }

    fun updateAudioOutput(audioOutput: AudioOutputInfo) {
        latestAudioOutput = audioOutput
        audioOutputDebounceJob?.cancel()
        audioOutputDebounceJob = scope.launch {
            delay(60L)
            broadcastAudioOutput()
        }
    }

    /**
     * Caches latest queue snapshot on the server without flooding BLE notifications on every
     * play/pause or track skip. Queue is streamed on demand when Controller sends REQUEST_QUEUE.
     */
    fun updatePlaybackQueue(queue: PlaybackQueueDto) {
        latestPlaybackQueue = queue
    }

    fun broadcastAllSnapshots() {
        broadcastMetadata()
        broadcastPlaybackState()
        broadcastAudioOutput()
        val artBytes = latestEncodedArtwork
        val artTrack = latestArtworkTrackId
        if (artBytes.isNotEmpty() && artTrack.isNotBlank()) {
            streamArtworkToSubscribers(artTrack, artBytes)
        }
    }

    private fun scheduleCoalescedMetadataBroadcast() {
        metadataDebounceJob?.cancel()
        metadataDebounceJob = scope.launch {
            delay(60L)
            broadcastMetadata()
        }
    }

    private fun scheduleCoalescedPlaybackBroadcast() {
        playbackDebounceJob?.cancel()
        playbackDebounceJob = scope.launch {
            delay(60L)
            broadcastPlaybackState()
        }
    }

    private fun broadcastMetadata() {
        notifySubscribersHighPriority(BleConstants.CHAR_METADATA_UUID) { mtu ->
            encodeMetadataForMtu(latestMetadata, (mtu - 3).coerceAtLeast(20))
        }
    }

    private fun broadcastPlaybackState() {
        notifySubscribersHighPriority(BleConstants.CHAR_PLAYBACK_STATE_UUID) { mtu ->
            val bytes = BleConstants.json
                .encodeToString(PlaybackStateDto.serializer(), latestPlaybackState)
                .toByteArray(Charsets.UTF_8)
            val maxLen = (mtu - 3).coerceAtLeast(20)
            if (bytes.size <= maxLen) bytes else bytes.copyOf(maxLen)
        }
    }

    private fun broadcastAudioOutput() {
        notifySubscribersHighPriority(BleConstants.CHAR_AUDIO_OUTPUT_UUID) { mtu ->
            encodeAudioOutputForMtu(latestAudioOutput, (mtu - 3).coerceAtLeast(20))
        }
    }

    fun broadcastPlaybackQueue() {
        activeQueueTransferJob?.cancel()
        val targets = connectedDevices.values.filter { dev ->
            subscribedCharacteristics[dev.address]?.contains(BleConstants.CHAR_PLAYBACK_QUEUE_UUID) == true
        }
        if (targets.isEmpty()) return

        val jsonBytes = BleConstants.json
            .encodeToString(PlaybackQueueDto.serializer(), latestPlaybackQueue)
            .toByteArray(Charsets.UTF_8)
        if (jsonBytes.isEmpty()) return

        val seqId = queueSeqCounter.getAndIncrement() and 0xFF
        activeQueueTransferJob = scope.launch {
            for (device in targets) {
                if (!isActive || !connectedDevices.containsKey(device.address)) break
                val mtu = deviceMtus[device.address] ?: BleConstants.BASELINE_MTU_FOR_240
                val packets = QueuePacketCodec.split(seqId, jsonBytes, mtu)
                for ((idx, packet) in packets.withIndex()) {
                    if (!isActive || !connectedDevices.containsKey(device.address)) break
                    operationQueue.enqueueLowPriority(
                        description = "queueChunk($idx/${packets.size})",
                        timeoutMs = 800L
                    ) {
                        sendNotificationInternal(
                            device = device,
                            characteristicUuid = BleConstants.CHAR_PLAYBACK_QUEUE_UUID,
                            payload = packet
                        )
                    }
                }
            }
        }
    }

    private fun streamArtworkToSubscribers(trackId: String, encodedBytes: ByteArray) {
        activeArtworkTransferJob?.cancel()
        operationQueue.cancelPendingLowPriority()

        val targets = connectedDevices.values.filter { dev ->
            subscribedCharacteristics[dev.address]?.contains(BleConstants.CHAR_ARTWORK_CHUNK_UUID) == true
        }
        if (targets.isEmpty() || encodedBytes.isEmpty()) return

        val seqId = artworkSeqCounter.getAndIncrement() and 0xFFFF

        activeArtworkTransferJob = scope.launch {
            // Let Metadata & PlaybackState notifications settle cleanly before streaming artwork chunks
            delay(250L)
            for (device in targets) {
                if (!isActive || latestMetadata.trackId != trackId) break
                val mtu = deviceMtus[device.address] ?: BleConstants.BASELINE_MTU_FOR_240
                val chunks = ArtworkCodec.splitIntoChunks(seqId, encodedBytes, mtu)
                for ((idx, chunk) in chunks.withIndex()) {
                    if (!isActive || latestMetadata.trackId != trackId) break
                    if (!connectedDevices.containsKey(device.address)) break

                    val sent = operationQueue.enqueueLowPriority(
                        description = "artworkChunk($idx/${chunks.size})",
                        timeoutMs = 800L
                    ) {
                        sendNotificationInternal(
                            device = device,
                            characteristicUuid = BleConstants.CHAR_ARTWORK_CHUNK_UUID,
                            payload = chunk
                        )
                    }
                    if (!sent && !connectedDevices.containsKey(device.address)) {
                        break
                    }
                }
            }
        }
    }

    private fun notifySubscribersHighPriority(
        characteristicUuid: UUID,
        payloadBuilder: (mtu: Int) -> ByteArray
    ) {
        val targets = connectedDevices.values.filter { dev ->
            subscribedCharacteristics[dev.address]?.contains(characteristicUuid) == true
        }
        if (targets.isEmpty()) return

        for (device in targets) {
            val mtu = deviceMtus[device.address] ?: BleConstants.DEFAULT_MTU
            operationQueue.launchHighPriority(
                description = "notify:${characteristicUuid.toString().take(8)}",
                timeoutMs = 800L
            ) {
                // Build payload right at dispatch time so the freshest state is always sent!
                val payload = payloadBuilder(mtu)
                sendNotificationInternal(device, characteristicUuid, payload)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendNotificationInternal(
        device: BluetoothDevice,
        characteristicUuid: UUID,
        payload: ByteArray
    ): Boolean {
        if (!BlePermissionHelper.hasConnectPermission(context)) return false
        val server = gattServer ?: return false
        val service = server.getService(BleConstants.SERVICE_UUID) ?: return false
        val characteristic = service.getCharacteristic(characteristicUuid) ?: return false

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val status = server.notifyCharacteristicChanged(device, characteristic, false, payload)
                status == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = payload
                @Suppress("DEPRECATION")
                server.notifyCharacteristicChanged(device, characteristic, false)
            }
        } catch (e: Exception) {
            Log.w(TAG, "notifyCharacteristicChanged failed", e)
            false
        }
    }

    private fun buildPocketTuneService(): BluetoothGattService {
        val service = BluetoothGattService(
            BleConstants.SERVICE_UUID,
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )

        val commandChar = BluetoothGattCharacteristic(
            BleConstants.CHAR_COMMAND_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )

        val metadataChar = createNotifyCharacteristic(
            uuid = BleConstants.CHAR_METADATA_UUID,
            readable = true
        )
        val playbackChar = createNotifyCharacteristic(
            uuid = BleConstants.CHAR_PLAYBACK_STATE_UUID,
            readable = true
        )
        val audioOutputChar = createNotifyCharacteristic(
            uuid = BleConstants.CHAR_AUDIO_OUTPUT_UUID,
            readable = true
        )
        val artworkChunkChar = createNotifyCharacteristic(
            uuid = BleConstants.CHAR_ARTWORK_CHUNK_UUID,
            readable = false
        )

        val artworkControlChar = BluetoothGattCharacteristic(
            BleConstants.CHAR_ARTWORK_CONTROL_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )

        val playbackQueueChar = createNotifyCharacteristic(
            uuid = BleConstants.CHAR_PLAYBACK_QUEUE_UUID,
            readable = false
        )

        service.addCharacteristic(commandChar)
        service.addCharacteristic(metadataChar)
        service.addCharacteristic(playbackChar)
        service.addCharacteristic(audioOutputChar)
        service.addCharacteristic(artworkChunkChar)
        service.addCharacteristic(artworkControlChar)
        service.addCharacteristic(playbackQueueChar)
        return service
    }

    private fun createNotifyCharacteristic(
        uuid: UUID,
        readable: Boolean
    ): BluetoothGattCharacteristic {
        val props = (if (readable) BluetoothGattCharacteristic.PROPERTY_READ else 0) or
            BluetoothGattCharacteristic.PROPERTY_NOTIFY
        val perms = if (readable) BluetoothGattCharacteristic.PERMISSION_READ else 0
        val characteristic = BluetoothGattCharacteristic(uuid, props, perms)
        val cccd = BluetoothGattDescriptor(
            BleConstants.CCCD_UUID,
            BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
        )
        characteristic.addDescriptor(cccd)
        return characteristic
    }

    private fun encodeMetadataForMtu(dto: MediaMetadataDto, maxBytes: Int): ByteArray {
        val full = BleConstants.json.encodeToString(dto).toByteArray(Charsets.UTF_8)
        if (full.size <= maxBytes) return full

        // Gracefully trim text fields if MTU is constrained so valid JSON is always delivered
        var limit = 48
        while (limit >= 4) {
            val trimmed = dto.copy(
                title = dto.title.take(limit),
                artist = dto.artist.take(limit),
                album = dto.album.take(limit / 2)
            )
            val candidate = BleConstants.json.encodeToString(trimmed).toByteArray(Charsets.UTF_8)
            if (candidate.size <= maxBytes) return candidate
            limit /= 2
        }
        return full.copyOf(maxBytes)
    }

    private fun encodeAudioOutputForMtu(dto: AudioOutputInfo, maxBytes: Int): ByteArray {
        val full = BleConstants.json.encodeToString(dto).toByteArray(Charsets.UTF_8)
        if (full.size <= maxBytes) return full
        val trimmed = dto.copy(name = dto.name.take(24))
        val candidate = BleConstants.json.encodeToString(trimmed).toByteArray(Charsets.UTF_8)
        return if (candidate.size <= maxBytes) candidate else candidate.copyOf(maxBytes)
    }

    private fun currentBytesForRead(uuid: UUID): ByteArray {
        return when (uuid) {
            BleConstants.CHAR_METADATA_UUID ->
                BleConstants.json.encodeToString(latestMetadata).toByteArray(Charsets.UTF_8)
            BleConstants.CHAR_PLAYBACK_STATE_UUID ->
                BleConstants.json.encodeToString(latestPlaybackState).toByteArray(Charsets.UTF_8)
            BleConstants.CHAR_AUDIO_OUTPUT_UUID ->
                BleConstants.json.encodeToString(latestAudioOutput).toByteArray(Charsets.UTF_8)
            else -> ByteArray(0)
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshConnectedControllersState() {
        val hasPerm = BlePermissionHelper.hasConnectPermission(context)
        // Show ONLY devices that have explicitly identified as a Controller via BLE handshake
        val list = verifiedControllerAddresses.mapNotNull { addr ->
            val device = connectedDevices[addr] ?: return@mapNotNull null
            val name = if (hasPerm) {
                try {
                    device.name ?: "リモコン端末"
                } catch (_: SecurityException) {
                    "リモコン端末"
                }
            } else {
                "リモコン端末"
            }
            ConnectedControllerInfo(
                address = device.address,
                name = name,
                mtu = deviceMtus[device.address] ?: BleConstants.DEFAULT_MTU
            )
        }
        _state.update { it.copy(connectedControllers = list) }
    }

    private val gattServerCallback = object : BluetoothGattServerCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                // Track raw GATT peer silently; do NOT display as controller until HELLO_CONTROLLER handshake!
                connectedDevices[device.address] = device
                deviceMtus.putIfAbsent(device.address, BleConstants.DEFAULT_MTU)
                subscribedCharacteristics.putIfAbsent(
                    device.address,
                    Collections.newSetFromMap(ConcurrentHashMap())
                )
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connectedDevices.remove(device.address)
                val wasVerified = verifiedControllerAddresses.remove(device.address)
                deviceMtus.remove(device.address)
                subscribedCharacteristics.remove(device.address)
                if (verifiedControllerAddresses.isEmpty()) {
                    activeArtworkTransferJob?.cancel()
                    operationQueue.clearAll()
                }
                if (wasVerified) {
                    refreshConnectedControllersState()
                }
                if (_state.value.isRunning) {
                    startAdvertisingInternal()
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            deviceMtus[device.address] = mtu
            refreshConnectedControllersState()
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            operationQueue.onOperationCallback(status == BluetoothGatt.GATT_SUCCESS)
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (!BlePermissionHelper.hasConnectPermission(context)) return
            if (offset == 0 && characteristic.uuid == BleConstants.CHAR_PLAYBACK_STATE_UUID) {
                onBeforeReadSnapshot?.invoke()
            }
            val full = currentBytesForRead(characteristic.uuid)
            val slice = when {
                offset <= 0 -> full
                offset < full.size -> full.copyOfRange(offset, full.size)
                else -> ByteArray(0)
            }
            try {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
            } catch (e: Exception) {
                Log.w(TAG, "sendResponse on read failed", e)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            if (responseNeeded && BlePermissionHelper.hasConnectPermission(context)) {
                try {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
                } catch (e: Exception) {
                    Log.w(TAG, "sendResponse on write failed", e)
                }
            }

            if (value == null || value.isEmpty()) return
            val payloadStr = value.toString(Charsets.UTF_8)

            when (characteristic.uuid) {
                BleConstants.CHAR_COMMAND_UUID -> {
                    try {
                        val command = BleConstants.json.decodeFromString<BleCommand>(payloadStr)
                        // Verify this peer as an active Controller upon receiving our custom protocol command
                        val isControllerCommand = command.cmd == BleCommand.HELLO_CONTROLLER &&
                            (command.mode.isNullOrBlank() || command.mode.equals("CONTROLLER", ignoreCase = true))
                        if (isControllerCommand || command.cmd != BleCommand.HELLO_CONTROLLER) {
                            connectedDevices[device.address] = device
                            if (verifiedControllerAddresses.add(device.address)) {
                                refreshConnectedControllersState()
                            }
                        }
                        if (command.cmd != BleCommand.HELLO_CONTROLLER) {
                            onCommandReceived?.invoke(command)
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Invalid BleCommand JSON: $payloadStr", e)
                    }
                }
                BleConstants.CHAR_ARTWORK_CONTROL_UUID -> {
                    try {
                        val req = BleConstants.json.decodeFromString<ArtworkControlDto>(payloadStr)
                        if (req.action == ArtworkControlDto.ACTION_REQUEST_ARTWORK) {
                            val art = latestEncodedArtwork
                            val targetId = req.trackId.ifBlank { latestArtworkTrackId }
                            if (art.isNotEmpty() && targetId == latestArtworkTrackId) {
                                streamArtworkToSubscribers(targetId, art)
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Invalid ArtworkControl JSON: $payloadStr", e)
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor
        ) {
            if (!BlePermissionHelper.hasConnectPermission(context)) return
            val subscribed = subscribedCharacteristics[device.address]
                ?.contains(descriptor.characteristic.uuid) == true
            val resp = if (subscribed) {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            } else {
                BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            }
            try {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, resp)
            } catch (_: Exception) {
            }
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            if (descriptor.uuid == BleConstants.CCCD_UUID) {
                val charUuid = descriptor.characteristic.uuid
                val set = subscribedCharacteristics.getOrPut(device.address) {
                    Collections.newSetFromMap(ConcurrentHashMap())
                }
                val enabled = value != null && (
                    value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ||
                        value.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
                    )
                if (enabled) {
                    set.add(charUuid)
                } else {
                    set.remove(charUuid)
                }
            }

            if (responseNeeded && BlePermissionHelper.hasConnectPermission(context)) {
                try {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
                } catch (_: Exception) {
                }
            }
        }
    }
}
