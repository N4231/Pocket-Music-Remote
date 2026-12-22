package com.n4231.bluetoothlemusicremotecontroller.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.n4231.bluetoothlemusicremotecontroller.PocketTuneApp
import com.n4231.bluetoothlemusicremotecontroller.data.AppRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Automatically restarts ReceiverService after device reboot when Receiver mode
 * and auto-start on boot are enabled in DataStore.
 */
class BootCompletedReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootCompletedReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val pendingResult = goAsync()
        val app = context.applicationContext as? PocketTuneApp
        if (app == null) {
            pendingResult.finish()
            return
        }

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val snapshot = app.container.settingsRepository.getSnapshot()
                if (snapshot.role == AppRole.RECEIVER &&
                    snapshot.autoStartOnBoot &&
                    snapshot.receiverServiceEnabled
                ) {
                    ReceiverService.start(context.applicationContext)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed auto-starting ReceiverService after boot", e)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
