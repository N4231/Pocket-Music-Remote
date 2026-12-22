package com.n4231.bluetoothlemusicremotecontroller.wear

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

object WearSyncPaths {
    const val PATH_STATE = "/pockettune/state"
    const val PATH_ARTWORK = "/pockettune/artwork"
    const val PATH_REQUEST_STATE = "/pockettune/request_state"
    const val PATH_FORCE_REFRESH = "/pockettune/force_refresh"
    const val PATH_SWITCH_TO_CONTROLLER = "/pockettune/switch_to_controller"
    const val PATH_COMMAND = "/pockettune/command"
    const val KEY_JSON = "json"
    const val KEY_ARTWORK_BYTES = "artwork_bytes"
}

@Serializable
data class WearRemoteStatePayload(
    val role: String = "CONTROLLER",
    val connectionStatus: String = "DISCONNECTED",
    val connectedDeviceName: String = "",
    val trackId: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val isPlaying: Boolean = false,
    val volume: Int = 0,
    val maxVolume: Int = 15,
    val shuffleMode: String = "off",
    val repeatMode: String = "off",
    val audioOutputType: String = "unknown",
    val audioOutputName: String = "",
    val audioOutputBattery: Int = -1
)

@Serializable
data class WearBleCommandPayload(
    val cmd: String,
    val mode: String? = null
)

data class WearWatchUiState(
    val hasReceivedPhoneState: Boolean = false,
    val isPhoneReachable: Boolean = false,
    val isSwitchingRole: Boolean = false,
    val payload: WearRemoteStatePayload = WearRemoteStatePayload(),
    val artworkBitmap: Bitmap? = null
)

/**
 * Wear OS Data Layer client communicating with the paired Android phone running PocketTune Remote.
 */
class WearSyncClient(private val context: Context) :
    DataClient.OnDataChangedListener,
    MessageClient.OnMessageReceivedListener {

    companion object {
        private const val TAG = "WearSyncClient"
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dataClient = Wearable.getDataClient(context)
    private val messageClient = Wearable.getMessageClient(context)
    private val nodeClient = Wearable.getNodeClient(context)

    private val _uiState = MutableStateFlow(WearWatchUiState())
    val uiState: StateFlow<WearWatchUiState> = _uiState.asStateFlow()

    fun start() {
        dataClient.addListener(this)
        messageClient.addListener(this)
        loadCachedDataAndRequestFreshState()
    }

    fun stop() {
        dataClient.removeListener(this)
        messageClient.removeListener(this)
    }

    fun release() {
        stop()
        scope.cancel()
    }

    fun loadCachedDataAndRequestFreshState() {
        scope.launch {
            try {
                // 1. Read any already-synced DataItems immediately
                val buffer = dataClient.dataItems.await()
                try {
                    for (item in buffer) {
                        val path = item.uri.path ?: continue
                        val map = DataMapItem.fromDataItem(item).dataMap
                        when (path) {
                            WearSyncPaths.PATH_STATE -> {
                                map.getString(WearSyncPaths.KEY_JSON)?.let { applyStateJson(it) }
                            }
                            WearSyncPaths.PATH_ARTWORK -> {
                                map.getByteArray(WearSyncPaths.KEY_ARTWORK_BYTES)?.let { applyArtworkBytes(it) }
                            }
                        }
                    }
                } finally {
                    buffer.release()
                }

                // 2. Ask connected phone to push fresh state
                val nodes = nodeClient.connectedNodes.await()
                _uiState.update { it.copy(isPhoneReachable = nodes.isNotEmpty()) }
                for (node in nodes) {
                    messageClient.sendMessage(node.id, WearSyncPaths.PATH_REQUEST_STATE, ByteArray(0)).await()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed requesting phone state", e)
            }
        }
    }

    fun requestSwitchPhoneToController() {
        _uiState.update { it.copy(isSwitchingRole = true) }
        sendMessageToPhone(WearSyncPaths.PATH_SWITCH_TO_CONTROLLER, ByteArray(0))
    }

    fun requestForceRefresh() {
        sendMessageToPhone(WearSyncPaths.PATH_FORCE_REFRESH, ByteArray(0))
        loadCachedDataAndRequestFreshState()
    }

    fun sendPlayPause() = sendCommand("play_pause")
    fun sendNext() = sendCommand("next")
    fun sendPrev() = sendCommand("prev")

    fun sendVolumeUp() {
        val current = _uiState.value.payload
        val nextVol = (current.volume + 1).coerceAtMost(current.maxVolume.coerceAtLeast(1))
        _uiState.update { it.copy(payload = it.payload.copy(volume = nextVol)) }
        sendCommand("vol_up")
    }

    fun sendVolumeDown() {
        val current = _uiState.value.payload
        val nextVol = (current.volume - 1).coerceAtLeast(0)
        _uiState.update { it.copy(payload = it.payload.copy(volume = nextVol)) }
        sendCommand("vol_down")
    }

    fun sendToggleShuffle() {
        val nextMode = if (_uiState.value.payload.shuffleMode == "on") "off" else "on"
        _uiState.update { it.copy(payload = it.payload.copy(shuffleMode = nextMode)) }
        sendCommand("shuffle_toggle", nextMode)
    }

    fun sendCycleRepeat() {
        val nextMode = when (_uiState.value.payload.repeatMode) {
            "off" -> "all"
            "all" -> "one"
            else -> "off"
        }
        _uiState.update { it.copy(payload = it.payload.copy(repeatMode = nextMode)) }
        sendCommand("repeat_cycle", nextMode)
    }

    private fun sendCommand(cmd: String, mode: String? = null) {
        val payload = json.encodeToString(
            WearBleCommandPayload.serializer(),
            WearBleCommandPayload(cmd = cmd, mode = mode)
        ).toByteArray(Charsets.UTF_8)
        sendMessageToPhone(WearSyncPaths.PATH_COMMAND, payload)
    }

    private fun sendMessageToPhone(path: String, data: ByteArray) {
        scope.launch {
            try {
                val nodes = nodeClient.connectedNodes.await()
                _uiState.update { it.copy(isPhoneReachable = nodes.isNotEmpty()) }
                for (node in nodes) {
                    messageClient.sendMessage(node.id, path, data).await()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed sending message '$path' to phone", e)
            }
        }
    }

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        try {
            for (event in dataEvents) {
                if (event.type != DataEvent.TYPE_CHANGED) continue
                val path = event.dataItem.uri.path ?: continue
                val map = DataMapItem.fromDataItem(event.dataItem).dataMap
                when (path) {
                    WearSyncPaths.PATH_STATE -> {
                        map.getString(WearSyncPaths.KEY_JSON)?.let { applyStateJson(it) }
                    }
                    WearSyncPaths.PATH_ARTWORK -> {
                        map.getByteArray(WearSyncPaths.KEY_ARTWORK_BYTES)?.let { applyArtworkBytes(it) }
                    }
                }
            }
        } finally {
            dataEvents.release()
        }
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path == WearSyncPaths.PATH_STATE) {
            val raw = messageEvent.data.toString(Charsets.UTF_8)
            applyStateJson(raw)
        }
    }

    private fun applyStateJson(rawJson: String) {
        try {
            val parsed = json.decodeFromString<WearRemoteStatePayload>(rawJson)
            _uiState.update {
                it.copy(
                    hasReceivedPhoneState = true,
                    isPhoneReachable = true,
                    isSwitchingRole = false,
                    payload = parsed
                )
            }

            if (parsed.role.equals("CONTROLLER", ignoreCase = true) &&
                parsed.connectionStatus == "CONNECTED"
            ) {
                WearOngoingNotificationService.updateOrStart(
                    context = context,
                    connectedDeviceName = parsed.connectedDeviceName,
                    trackTitle = parsed.title,
                    trackArtist = parsed.artist
                )
            } else {
                WearOngoingNotificationService.stop(context)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed decoding WearRemoteStatePayload", e)
        }
    }

    private fun applyArtworkBytes(bytes: ByteArray) {
        val bmp = if (bytes.isNotEmpty()) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } else {
            null
        }
        _uiState.update { it.copy(artworkBitmap = bmp) }
    }
}
