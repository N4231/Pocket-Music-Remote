package com.n4231.bluetoothlemusicremotecontroller.wear

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.n4231.bluetoothlemusicremotecontroller.ble.ArtworkCodec
import com.n4231.bluetoothlemusicremotecontroller.ble.BleConstants
import com.n4231.bluetoothlemusicremotecontroller.ble.ControllerBleState
import com.n4231.bluetoothlemusicremotecontroller.data.AppRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.Serializable

object WearPaths {
    const val PATH_STATE = "/pockettune/state"
    const val PATH_ARTWORK = "/pockettune/artwork"
    const val PATH_REQUEST_STATE = "/pockettune/request_state"
    const val PATH_FORCE_REFRESH = "/pockettune/force_refresh"
    const val PATH_SWITCH_TO_CONTROLLER = "/pockettune/switch_to_controller"
    const val PATH_COMMAND = "/pockettune/command"
    const val KEY_JSON = "json"
    const val KEY_TRACK_ID = "track_id"
    const val KEY_ARTWORK_BYTES = "artwork_bytes"
    const val KEY_TIMESTAMP = "ts"
}

@Serializable
data class WearRemoteStatePayload(
    val role: String = AppRole.CONTROLLER.name,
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

/**
 * Synchronizes Controller role state, playback metadata, audio output, and album artwork
 * from the phone to any connected Wear OS watch via Google Play Services Wearable Data Layer.
 */
class PhoneWearSyncManager(private val context: Context) {

    companion object {
        private const val TAG = "PhoneWearSyncManager"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var lastPushedStateJson: String = ""
    @Volatile
    private var lastPushedArtworkTrackId: String = ""
    @Volatile
    private var lastPushedArtworkRef: Bitmap? = null

    fun syncState(role: AppRole, bleState: ControllerBleState, force: Boolean = false) {
        val payload = WearRemoteStatePayload(
            role = role.name,
            connectionStatus = bleState.connectionStatus.name,
            connectedDeviceName = bleState.connectedDeviceName,
            trackId = bleState.metadata.trackId,
            title = bleState.metadata.title,
            artist = bleState.metadata.artist,
            album = bleState.metadata.album,
            isPlaying = bleState.playbackState.isPlaying,
            volume = bleState.playbackState.volume,
            maxVolume = bleState.playbackState.maxVolume,
            shuffleMode = bleState.playbackState.shuffleMode,
            repeatMode = bleState.playbackState.repeatMode,
            audioOutputType = bleState.audioOutput.type,
            audioOutputName = bleState.audioOutput.name,
            audioOutputBattery = bleState.audioOutput.battery
        )
        val json = BleConstants.json.encodeToString(WearRemoteStatePayload.serializer(), payload)

        if (force || json != lastPushedStateJson) {
            lastPushedStateJson = json
            pushStateJson(json)
        }

        val bmp = bleState.artworkBitmap
        val trackId = bleState.metadata.trackId
        if (force || trackId != lastPushedArtworkTrackId || bmp !== lastPushedArtworkRef) {
            lastPushedArtworkTrackId = trackId
            lastPushedArtworkRef = bmp
            pushArtwork(trackId, bmp)
        }
    }

    private fun pushStateJson(json: String) {
        scope.launch {
            try {
                val dataReq = PutDataMapRequest.create(WearPaths.PATH_STATE).apply {
                    dataMap.putString(WearPaths.KEY_JSON, json)
                    dataMap.putLong(WearPaths.KEY_TIMESTAMP, System.currentTimeMillis())
                }.asPutDataRequest().setUrgent()

                Wearable.getDataClient(context).putDataItem(dataReq).await()

                val bytes = json.toByteArray(Charsets.UTF_8)
                val nodes = Wearable.getNodeClient(context).connectedNodes.await()
                val msgClient = Wearable.getMessageClient(context)
                for (node in nodes) {
                    try {
                        msgClient.sendMessage(node.id, WearPaths.PATH_STATE, bytes).await()
                    } catch (_: Exception) {
                    }
                }
            } catch (e: Exception) {
                // Gracefully ignored on phones without Wear OS / Play Services installed
                Log.d(TAG, "Wear state sync skipped: ${e.message}")
            }
        }
    }

    private fun pushArtwork(trackId: String, bitmap: Bitmap?) {
        scope.launch {
            try {
                val encoded = if (bitmap != null) {
                    ArtworkCodec.encodeBitmap(bitmap, maxDimensionPx = 220)
                } else {
                    ByteArray(0)
                }
                val dataReq = PutDataMapRequest.create(WearPaths.PATH_ARTWORK).apply {
                    dataMap.putString(WearPaths.KEY_TRACK_ID, trackId)
                    dataMap.putByteArray(WearPaths.KEY_ARTWORK_BYTES, encoded)
                    dataMap.putLong(WearPaths.KEY_TIMESTAMP, System.currentTimeMillis())
                }.asPutDataRequest().setUrgent()

                Wearable.getDataClient(context).putDataItem(dataReq).await()
            } catch (e: Exception) {
                Log.d(TAG, "Wear artwork sync skipped: ${e.message}")
            }
        }
    }
}
