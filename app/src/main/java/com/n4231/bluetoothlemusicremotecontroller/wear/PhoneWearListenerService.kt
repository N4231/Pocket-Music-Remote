package com.n4231.bluetoothlemusicremotecontroller.wear

import android.util.Log
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import com.n4231.bluetoothlemusicremotecontroller.PocketTuneApp
import com.n4231.bluetoothlemusicremotecontroller.ble.BleConstants
import com.n4231.bluetoothlemusicremotecontroller.data.model.BleCommand

/**
 * Receives commands and role-switch requests from the Wear OS companion app.
 */
class PhoneWearListenerService : WearableListenerService() {

    companion object {
        private const val TAG = "PhoneWearListener"
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        val app = application as? PocketTuneApp ?: return
        val container = app.container

        when (messageEvent.path) {
            WearPaths.PATH_REQUEST_STATE -> {
                container.phoneWearSyncManager.syncState(
                    role = container.currentRoleState.value,
                    bleState = container.bleClientManager.state.value,
                    force = true
                )
            }

            WearPaths.PATH_FORCE_REFRESH -> {
                container.bleClientManager.forceReconnectAndSync()
                container.phoneWearSyncManager.syncState(
                    role = container.currentRoleState.value,
                    bleState = container.bleClientManager.state.value,
                    force = true
                )
            }

            WearPaths.PATH_SWITCH_TO_CONTROLLER -> {
                container.switchToControllerFromExternal()
            }

            WearPaths.PATH_COMMAND -> {
                val json = messageEvent.data?.toString(Charsets.UTF_8) ?: return
                try {
                    val cmd = BleConstants.json.decodeFromString<BleCommand>(json)
                    container.bleClientManager.sendCommand(cmd)
                } catch (e: Exception) {
                    Log.w(TAG, "Invalid Wear BleCommand payload: $json", e)
                }
            }
        }
    }
}
