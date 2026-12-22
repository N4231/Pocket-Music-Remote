package com.n4231.bluetoothlemusicremotecontroller.wear

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status

/**
 * Publishes a Wear OS Ongoing Activity live notification (displayed on the Watchface Ongoing Pill
 * and Galaxy Watch Now Bar) showing "○○に接続中" along with the currently playing track.
 */
class WearOngoingNotificationService : Service() {

    companion object {
        private const val TAG = "WearOngoingNotif"
        private const val CHANNEL_ID = "wear_remote_ongoing_channel"
        private const val NOTIFICATION_ID = 5201

        private const val EXTRA_DEVICE_NAME = "extra_device_name"
        private const val EXTRA_TRACK_TITLE = "extra_track_title"
        private const val EXTRA_TRACK_ARTIST = "extra_track_artist"

        fun updateOrStart(
            context: Context,
            connectedDeviceName: String,
            trackTitle: String,
            trackArtist: String
        ) {
            val appCtx = context.applicationContext
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    appCtx,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }

            val intent = Intent(appCtx, WearOngoingNotificationService::class.java).apply {
                putExtra(EXTRA_DEVICE_NAME, connectedDeviceName)
                putExtra(EXTRA_TRACK_TITLE, trackTitle)
                putExtra(EXTRA_TRACK_ARTIST, trackArtist)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Unable to start WearOngoingNotificationService", e)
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
                appCtx.stopService(Intent(appCtx, WearOngoingNotificationService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val deviceName = intent?.getStringExtra(EXTRA_DEVICE_NAME).orEmpty()
        val trackTitle = intent?.getStringExtra(EXTRA_TRACK_TITLE).orEmpty()
        val trackArtist = intent?.getStringExtra(EXTRA_TRACK_ARTIST).orEmpty()

        val notification = buildOngoingNotification(deviceName, trackTitle, trackArtist)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed on Wear OS", e)
            stopSelf()
            return START_NOT_STICKY
        }

        return START_STICKY
    }

    private fun buildOngoingNotification(
        deviceName: String,
        trackTitle: String,
        trackArtist: String
    ): Notification {
        val openIntent = Intent(this, WearMainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val touchPendingIntent = PendingIntent.getActivity(this, 200, openIntent, piFlags)

        val statusText = if (deviceName.isNotBlank()) {
            "${deviceName}に接続中"
        } else {
            "リモコン接続中"
        }

        val contentLine = when {
            trackTitle.isNotBlank() && trackArtist.isNotBlank() -> "$trackTitle - $trackArtist"
            trackTitle.isNotBlank() -> trackTitle
            else -> "タップして操作を開く"
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_wear_remote)
            .setContentTitle(statusText)
            .setContentText(contentLine)
            .setContentIntent(touchPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        val ongoingStatus = Status.Builder()
            .addTemplate("#status#")
            .addPart("status", Status.TextPart(statusText))
            .build()

        val ongoingActivity = OngoingActivity.Builder(applicationContext, NOTIFICATION_ID, builder)
            .setStaticIcon(R.drawable.ic_wear_remote)
            .setTouchIntent(touchPendingIntent)
            .setStatus(ongoingStatus)
            .build()

        ongoingActivity.apply(applicationContext)
        return builder.build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "リモコン接続ライブ通知",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "接続中の端末名と再生状況をウォッチフェイス・Now Bar に表示します"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        (getSystemService(NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIFICATION_ID)
        super.onDestroy()
    }
}
