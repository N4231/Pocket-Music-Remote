package com.n4231.bluetoothlemusicremotecontroller.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.n4231.bluetoothlemusicremotecontroller.MainActivity
import com.n4231.bluetoothlemusicremotecontroller.PocketTuneApp
import com.n4231.bluetoothlemusicremotecontroller.R
import com.n4231.bluetoothlemusicremotecontroller.ble.BlePermissionHelper
import com.n4231.bluetoothlemusicremotecontroller.ble.PeripheralSupportStatus
import com.n4231.bluetoothlemusicremotecontroller.data.model.AudioOutputInfo
import com.n4231.bluetoothlemusicremotecontroller.data.model.MediaMetadataDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.PlaybackQueueDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.PlaybackStateDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Resident Foreground Service for the Receiver role.
 * Keeps BLE GATT Server alive when the screen is off inside a bag.
 */
class ReceiverService : Service() {

    companion object {
        private const val TAG = "ReceiverService"
        private const val CHANNEL_ID = "pocket_tune_receiver_channel"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_START = "com.n4231.bluetoothlemusicremotecontroller.action.START_RECEIVER"
        private const val ACTION_STOP = "com.n4231.bluetoothlemusicremotecontroller.action.STOP_RECEIVER"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(context: Context): Boolean {
            val appCtx = context.applicationContext
            if (BlePermissionHelper.checkPeripheralSupport(appCtx) == PeripheralSupportStatus.UNSUPPORTED) {
                return false
            }
            if (!BlePermissionHelper.hasConnectPermission(appCtx) ||
                !BlePermissionHelper.hasAdvertisePermission(appCtx)
            ) {
                return false
            }

            val intent = Intent(appCtx, ReceiverService::class.java).apply {
                action = ACTION_START
            }
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start ReceiverService", e)
                false
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            _isRunning.value = false
            try {
                val nm = appCtx.getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
                nm?.cancel(NOTIFICATION_ID)
            } catch (_: Exception) {
            }
            try {
                appCtx.stopService(Intent(appCtx, ReceiverService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observersStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdownServiceFromUserAction()
            return START_NOT_STICKY
        }

        if (!promoteToForeground("リモコンの接続を待機中", "バックグラウンドで待機しています")) {
            stopSelf()
            return START_NOT_STICKY
        }

        _isRunning.value = true
        startReceiverComponents()
        return START_STICKY
    }

    private fun startReceiverComponents() {
        val container = (application as PocketTuneApp).container
        val server = container.bleServerManager
        val audioMonitor = container.audioOutputMonitor

        server.onCommandReceived = { cmd ->
            MediaMonitorListener.executeCommand(applicationContext, cmd)
        }
        server.onBeforeReadSnapshot = {
            MediaMonitorListener.refreshSessionSnapshot(applicationContext)
        }
        MediaMonitorListener.onRefreshAllRequested = {
            audioMonitor.refreshCurrentOutput()
            server.broadcastAllSnapshots()
        }
        MediaMonitorListener.onQueueRefreshRequested = {
            server.broadcastPlaybackQueue()
        }

        audioMonitor.start()
        server.startServer()
        MediaMonitorListener.refreshSessionSnapshot(applicationContext)

        if (observersStarted) return
        observersStarted = true

        serviceScope.launch {
            var prevMeta: MediaMetadataDto? = null
            var prevArtRef: Any? = null
            var prevPlayback: PlaybackStateDto? = null
            var prevQueue: PlaybackQueueDto? = null

            MediaMonitorListener.mediaSnapshot.collect { snap ->
                if (snap.metadata != prevMeta || snap.artworkBitmap !== prevArtRef) {
                    prevMeta = snap.metadata
                    prevArtRef = snap.artworkBitmap
                    server.updateMetadataAndArtwork(snap.metadata, snap.artworkBitmap)
                }
                if (snap.playbackState != prevPlayback) {
                    prevPlayback = snap.playbackState
                    server.updatePlaybackState(snap.playbackState)
                }
                if (snap.playbackQueue != prevQueue) {
                    prevQueue = snap.playbackQueue
                    server.updatePlaybackQueue(snap.playbackQueue)
                }
            }
        }

        serviceScope.launch {
            var prevOutput: AudioOutputInfo? = null
            audioMonitor.audioOutput.collect { outputInfo ->
                if (outputInfo != prevOutput) {
                    prevOutput = outputInfo
                    server.updateAudioOutput(outputInfo)
                }
            }
        }

        // Poll receiver phone battery level every 30 seconds
        serviceScope.launch {
            while (isActive) {
                delay(30_000L)
                audioMonitor.refreshCurrentOutput()
            }
        }

        serviceScope.launch {
            combine(
                server.state,
                MediaMonitorListener.mediaSnapshot
            ) { bleState, mediaSnap ->
                val title = when {
                    bleState.connectedControllers.isNotEmpty() -> {
                        val names = bleState.connectedControllers.joinToString(", ") { it.name }
                        "リモコン接続中 ($names)"
                    }
                    bleState.isPairingMode ->
                        "ペアリング受付中 (残り ${bleState.pairingRemainingSeconds}秒)"
                    else -> "リモコンの接続を待機中"
                }
                val trackLine = if (mediaSnap.metadata.title.isNotBlank()) {
                    "♪ ${mediaSnap.metadata.title} - ${mediaSnap.metadata.artist.ifBlank { "不明なアーティスト" }}"
                } else if (bleState.isAdvertising) {
                    "接続待機中・カバン内動作OK"
                } else {
                    bleState.errorMessage ?: "接続準備中"
                }
                title to trackLine
            }.collect { (title, subtitle) ->
                if (_isRunning.value) {
                    updateNotification(title, subtitle)
                }
            }
        }
    }

    private fun promoteToForeground(title: String, content: String): Boolean {
        val notification = buildNotification(title, content)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (se: SecurityException) {
            Log.e(TAG, "SecurityException starting foreground service", se)
            false
        } catch (e: Exception) {
            Log.e(TAG, "Exception starting foreground service", e)
            false
        }
    }

    private fun updateNotification(title: String, content: String) {
        if (!_isRunning.value) return
        if (!BlePermissionHelper.hasPostNotificationsPermission(this)) return
        val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
        try {
            nm.notify(NOTIFICATION_ID, buildNotification(title, content))
        } catch (_: Exception) {
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "リモコン待機",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "リモコンからの接続と再生情報同期をバックグラウンドで維持します"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(title: String, content: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val contentPendingIntent = PendingIntent.getActivity(this, 0, openIntent, piFlags)

        val stopIntent = Intent(this, ReceiverService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(this, 1, stopIntent, piFlags)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_remote)
            .setContentTitle(title)
            .setContentText(content)
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "待機停止",
                stopPendingIntent
            )
            .build()
    }

    private fun shutdownServiceFromUserAction() {
        _isRunning.value = false
        serviceScope.cancel()
        val container = (application as PocketTuneApp).container
        // Persist receiverServiceEnabled=false so the UI switch turns OFF and won't auto-restart!
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            container.settingsRepository.setReceiverServiceEnabled(false)
        }
        MediaMonitorListener.onRefreshAllRequested = null
        MediaMonitorListener.onQueueRefreshRequested = null
        container.bleServerManager.onCommandReceived = null
        container.bleServerManager.onBeforeReadSnapshot = null
        container.bleServerManager.stopServer()
        container.audioOutputMonitor.stop()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        (getSystemService(NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIFICATION_ID)
        stopSelf()
    }

    override fun onDestroy() {
        _isRunning.value = false
        serviceScope.cancel()
        val container = (application as PocketTuneApp).container
        MediaMonitorListener.onRefreshAllRequested = null
        MediaMonitorListener.onQueueRefreshRequested = null
        container.bleServerManager.onCommandReceived = null
        container.bleServerManager.onBeforeReadSnapshot = null
        container.bleServerManager.stopServer()
        container.audioOutputMonitor.stop()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        (getSystemService(NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIFICATION_ID)
        super.onDestroy()
    }
}
