package com.n4231.bluetoothlemusicremotecontroller

import android.app.Activity
import android.os.Bundle
import com.n4231.bluetoothlemusicremotecontroller.data.AppRole
import com.n4231.bluetoothlemusicremotecontroller.data.model.BleCommand
import com.n4231.bluetoothlemusicremotecontroller.media.MediaMonitorListener

/**
 * Headless trampoline activity invoked by Launcher Long-Press App Shortcuts
 * (Play/Pause, Next, Previous) to trigger media actions immediately without opening full UI.
 */
class ShortcutActionActivity : Activity() {

    companion object {
        const val ACTION_PLAY_PAUSE = "com.n4231.bluetoothlemusicremotecontroller.shortcut.PLAY_PAUSE"
        const val ACTION_NEXT = "com.n4231.bluetoothlemusicremotecontroller.shortcut.NEXT"
        const val ACTION_PREV = "com.n4231.bluetoothlemusicremotecontroller.shortcut.PREV"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val command = when (intent?.action) {
            ACTION_PLAY_PAUSE -> BleCommand(cmd = BleCommand.PLAY_PAUSE)
            ACTION_NEXT -> BleCommand(cmd = BleCommand.NEXT)
            ACTION_PREV -> BleCommand(cmd = BleCommand.PREV)
            else -> null
        }

        if (command != null) {
            val container = (application as? PocketTuneApp)?.container
            if (container != null) {
                if (container.currentRoleState.value == AppRole.RECEIVER) {
                    MediaMonitorListener.executeCommand(applicationContext, command)
                } else {
                    container.bleClientManager.sendCommand(command)
                }
            }
        }

        finish()
    }
}
