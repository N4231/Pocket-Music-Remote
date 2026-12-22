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
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media.VolumeProviderCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.n4231.bluetoothlemusicremotecontroller.MainActivity
import com.n4231.bluetoothlemusicremotecontroller.PocketTuneApp
import com.n4231.bluetoothlemusicremotecontroller.R
import com.n4231.bluetoothlemusicremotecontroller.ble.BlePermissionHelper
import com.n4231.bluetoothlemusicremotecontroller.ble.ConnectionStatus
import com.n4231.bluetoothlemusicremotecontroller.ble.ControllerBleState
import com.n4231.bluetoothlemusicremotecontroller.data.model.BleCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Live Media Notification Service for the Controller role.
 *
 * Publishes an active [MediaSessionCompat] + [MediaStyle] foreground notification so Android
 * SystemUI Media Controls, Lockscreen Controls, and Samsung Galaxy Now Bar display the
 * connected playback device, track metadata, artwork, and interactive transport controls.
 */
class ControllerNotificationService : Service() {

    companion object {
        private const val TAG = "ControllerNotifService"
        private const val CHANNEL_ID = "pocket_tune_controller_media_channel"
        private const val NOTIFICATION_ID = 4202

        private const val ACTION_START = "com.n4231.bluetoothlemusicremotecontroller.controller.START"
        private const val ACTION_PREV = "com.n4231.bluetoothlemusicremotecontroller.controller.PREV"
        private const val ACTION_PLAY_PAUSE = "com.n4231.bluetoothlemusicremotecontroller.controller.PLAY_PAUSE"
        private const val ACTION_NEXT = "com.n4231.bluetoothlemusicremotecontroller.controller.NEXT"

        fun start(context: Context) {
            val appCtx = context.applicationContext
            if (!BlePermissionHelper.hasConnectPermission(appCtx)) return
            val intent = Intent(appCtx, ControllerNotificationService::class.java).apply {
                action = ACTION_START
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Unable to start ControllerNotificationService", e)
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            try {
                (appCtx.getSystemService(NOTIFICATION_SERVICE) as? NotificationManager)
                    ?.cancel(NOTIFICATION_ID)
            } catch (_: Exception) {
            }
            try {
                appCtx.stopService(Intent(appCtx, ControllerNotificationService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaSession: MediaSessionCompat? = null
    private var remoteVolumeProvider: VolumeProviderCompat? = null
    private var lastRemoteMaxVolume: Int = 15
    private var observing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        initMediaSession()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as PocketTuneApp).container

        when (intent?.action) {
            ACTION_PREV -> {
                container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.PREV))
                return START_STICKY
            }
            ACTION_PLAY_PAUSE -> {
                container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.PLAY_PAUSE))
                return START_STICKY
            }
            ACTION_NEXT -> {
                container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.NEXT))
                return START_STICKY
            }
        }

        val currentState = container.bleClientManager.state.value
        updateMediaSessionState(currentState)
        if (!promoteToForeground(buildMediaNotification(currentState))) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!observing) {
            observing = true
            serviceScope.launch {
                container.bleClientManager.state.collect { bleState ->
                    if (bleState.connectionStatus == ConnectionStatus.DISCONNECTED) {
                        shutdownSelf()
                        return@collect
                    }
                    updateMediaSessionState(bleState)
                    updateNotification(buildMediaNotification(bleState))
                }
            }
        }

        return START_STICKY
    }

    private fun initMediaSession() {
        val container = (application as PocketTuneApp).container
        val initPb = container.bleClientManager.state.value.playbackState
        val initMax = initPb.maxVolume.coerceAtLeast(1)
        val initVol = initPb.volume.coerceIn(0, initMax)

        val provider = createRemoteVolumeProvider(container, initMax, initVol)
        remoteVolumeProvider = provider
        lastRemoteMaxVolume = initMax

        val session = MediaSessionCompat(this, "PocketMusicRemoteControllerSession").apply {
            // CRITICAL: Use PLAYBACK_TYPE_REMOTE so Android SystemUI & Galaxy Now Bar show Live Media Controls
            // WITHOUT hijacking local audio focus or stealing multipoint Bluetooth earbuds from the Receiver phone!
            setPlaybackToRemote(provider)
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.PLAY))
                }

                override fun onPause() {
                    container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.PAUSE))
                }

                override fun onSkipToNext() {
                    container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.NEXT))
                }

                override fun onSkipToPrevious() {
                    container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.PREV))
                }

                override fun onSeekTo(pos: Long) {
                    container.bleClientManager.sendCommand(
                        BleCommand(cmd = BleCommand.SEEK_TO, positionMs = pos.coerceAtLeast(0L))
                    )
                }
            })
            isActive = true
        }
        mediaSession = session
    }

    private fun createRemoteVolumeProvider(
        container: com.n4231.bluetoothlemusicremotecontroller.AppContainer,
        maxVolume: Int,
        currentVolume: Int
    ): VolumeProviderCompat {
        return object : VolumeProviderCompat(VOLUME_CONTROL_ABSOLUTE, maxVolume, currentVolume) {
            override fun onSetVolumeTo(volume: Int) {
                val clamped = volume.coerceIn(0, maxVolume)
                this.currentVolume = clamped
                container.bleClientManager.sendCommand(
                    BleCommand(cmd = BleCommand.VOL_SET, value = clamped)
                )
            }

            override fun onAdjustVolume(direction: Int) {
                if (direction > 0) {
                    container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.VOL_UP))
                } else if (direction < 0) {
                    container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.VOL_DOWN))
                }
            }
        }
    }

    private fun updateMediaSessionState(bleState: ControllerBleState) {
        val session = mediaSession ?: return
        val meta = bleState.metadata
        val pb = bleState.playbackState

        val safeMax = pb.maxVolume.coerceAtLeast(1)
        val safeVol = pb.volume.coerceIn(0, safeMax)
        if (safeMax != lastRemoteMaxVolume) {
            val container = (application as PocketTuneApp).container
            val newProvider = createRemoteVolumeProvider(container, safeMax, safeVol)
            remoteVolumeProvider = newProvider
            lastRemoteMaxVolume = safeMax
            session.setPlaybackToRemote(newProvider)
        } else {
            remoteVolumeProvider?.currentVolume = safeVol
        }

        val metadataBuilder = MediaMetadataCompat.Builder()
            .putString(
                MediaMetadataCompat.METADATA_KEY_TITLE,
                meta.title.ifBlank { "Pocket Music Remote" }
            )
            .putString(
                MediaMetadataCompat.METADATA_KEY_ARTIST,
                meta.artist.ifBlank {
                    "接続先: ${bleState.connectedDeviceName.ifBlank { "受信端末" }}"
                }
            )
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, meta.album)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, meta.durationMs.coerceAtLeast(0L))

        bleState.artworkBitmap?.let { bmp ->
            metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bmp)
        }
        session.setMetadata(metadataBuilder.build())

        val compatState = when {
            bleState.connectionStatus != ConnectionStatus.CONNECTED -> PlaybackStateCompat.STATE_CONNECTING
            pb.isPlaying -> PlaybackStateCompat.STATE_PLAYING
            else -> PlaybackStateCompat.STATE_PAUSED
        }

        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SEEK_TO

        val speed = if (compatState == PlaybackStateCompat.STATE_PLAYING) 1.0f else 0.0f
        val stateCompat = PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(compatState, pb.positionMs.coerceAtLeast(0L), speed)
            .build()
        session.setPlaybackState(stateCompat)
    }

    private fun buildMediaNotification(bleState: ControllerBleState): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val openPendingIntent = PendingIntent.getActivity(this, 10, openIntent, piFlags)

        val prevPending = serviceActionPendingIntent(ACTION_PREV, 11, piFlags)
        val playPausePending = serviceActionPendingIntent(ACTION_PLAY_PAUSE, 12, piFlags)
        val nextPending = serviceActionPendingIntent(ACTION_NEXT, 13, piFlags)

        val isPlaying = bleState.playbackState.isPlaying
        val connectedPeer = bleState.connectedDeviceName.ifBlank { bleState.connectedDeviceAddress }
        val statusPrefix = when (bleState.connectionStatus) {
            ConnectionStatus.CONNECTED -> "接続中: $connectedPeer"
            ConnectionStatus.RECONNECTING -> "再接続中: $connectedPeer"
            else -> "接続処理中"
        }

        val title = bleState.metadata.title.ifBlank { "再生中の曲なし" }
        val artist = bleState.metadata.artist.ifBlank { statusPrefix }

        val style = MediaStyle()
            .setShowActionsInCompactView(0, 1, 2)
        mediaSession?.sessionToken?.let { token ->
            style.setMediaSession(token)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_remote)
            .setContentTitle(title)
            .setContentText(artist)
            .setSubText(statusPrefix)
            .setLargeIcon(bleState.artworkBitmap)
            .setContentIntent(openPendingIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOnlyAlertOnce(true)
            .setOngoing(isPlaying)
            .addAction(R.drawable.ic_media_prev, "前の曲", prevPending)
            .addAction(
                if (isPlaying) R.drawable.ic_media_pause else R.drawable.ic_media_play,
                if (isPlaying) "一時停止" else "再生",
                playPausePending
            )
            .addAction(R.drawable.ic_media_next, "次の曲", nextPending)
            .setStyle(style)
            .build()
    }

    private fun serviceActionPendingIntent(
        action: String,
        requestCode: Int,
        flags: Int
    ): PendingIntent {
        val intent = Intent(this, ControllerNotificationService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(this, requestCode, intent, flags)
    }

    private fun promoteToForeground(notification: Notification): Boolean {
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
        } catch (e: Exception) {
            Log.w(TAG, "Failed starting ControllerNotificationService foreground", e)
            false
        }
    }

    private fun updateNotification(notification: Notification) {
        if (!BlePermissionHelper.hasPostNotificationsPermission(this)) return
        val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
        try {
            nm.notify(NOTIFICATION_ID, notification)
        } catch (_: Exception) {
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "リモコン再生コントロール",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "接続中の端末と再生状況・曲のコントロールを通知とライブ表示に表示します"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun shutdownSelf() {
        releaseSessionAndNotification()
        stopSelf()
    }

    private fun releaseSessionAndNotification() {
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        (getSystemService(NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIFICATION_ID)
    }

    override fun onDestroy() {
        serviceScope.cancel()
        releaseSessionAndNotification()
        super.onDestroy()
    }
}
