package com.n4231.bluetoothlemusicremotecontroller.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import com.n4231.bluetoothlemusicremotecontroller.MainActivity
import com.n4231.bluetoothlemusicremotecontroller.PocketTuneApp
import com.n4231.bluetoothlemusicremotecontroller.R
import com.n4231.bluetoothlemusicremotecontroller.ble.ConnectionStatus
import com.n4231.bluetoothlemusicremotecontroller.data.AppRole
import com.n4231.bluetoothlemusicremotecontroller.data.model.BleCommand

/**
 * Home Screen AppWidgetProvider:
 * - Controller role: Music remote widget (artwork, track title/artist, Prev / Play-Pause / Next).
 * - Receiver role: Shows standby status and connected remote controller device names.
 */
class PocketTuneWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_WIDGET_PREV = "com.n4231.bluetoothlemusicremotecontroller.widget.PREV"
        const val ACTION_WIDGET_PLAY_PAUSE = "com.n4231.bluetoothlemusicremotecontroller.widget.PLAY_PAUSE"
        const val ACTION_WIDGET_NEXT = "com.n4231.bluetoothlemusicremotecontroller.widget.NEXT"

        fun updateAllWidgets(context: Context) {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val component = ComponentName(appCtx, PocketTuneWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isEmpty()) return

            val views = buildRemoteViews(appCtx)
            for (id in ids) {
                manager.updateAppWidget(id, views)
            }
        }

        private fun buildRemoteViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_pocket_tune)
            val app = context.applicationContext as? PocketTuneApp
            val container = app?.container

            val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPending = PendingIntent.getActivity(context, 100, openIntent, piFlags)
            views.setOnClickPendingIntent(R.id.widget_root, openPending)

            if (container == null) {
                return views
            }

            val currentRole = container.currentRoleState.value

            if (currentRole == AppRole.RECEIVER) {
                val server = container.bleServerManager.state.value
                val peers = server.connectedControllers
                views.setViewVisibility(R.id.widget_controls_container, View.GONE)
                views.setImageViewResource(R.id.widget_artwork, R.drawable.ic_stat_remote)

                val statusText = when {
                    peers.isNotEmpty() -> "受信モード • 接続中 (${peers.size}台)"
                    server.isPairingMode -> "受信モード • ペアリング受付中"
                    server.isAdvertising -> "受信モード • 接続待機中"
                    else -> "受信モード • 待機停止中"
                }
                val titleText = if (peers.isNotEmpty()) {
                    "接続中リモコン: ${peers.joinToString(", ") { it.name }}"
                } else {
                    "接続中のリモコン端末なし"
                }
                val subText = if (peers.isNotEmpty()) {
                    peers.joinToString(", ") { it.address }
                } else {
                    "タップして受信画面を開く"
                }

                views.setTextViewText(R.id.widget_status_badge, statusText)
                views.setTextViewText(R.id.widget_title, titleText)
                views.setTextViewText(R.id.widget_subtitle, subText)
            } else {
                val client = container.bleClientManager.state.value
                views.setViewVisibility(R.id.widget_controls_container, View.VISIBLE)

                val statusText = when (client.connectionStatus) {
                    ConnectionStatus.CONNECTED ->
                        "接続中: ${client.connectedDeviceName.ifBlank { client.connectedDeviceAddress }}"
                    ConnectionStatus.RECONNECTING -> "再接続中..."
                    ConnectionStatus.CONNECTING -> "接続処理中..."
                    else -> "リモコン • 未接続"
                }
                val titleText = client.metadata.title.ifBlank {
                    if (client.connectionStatus == ConnectionStatus.CONNECTED) {
                        "再生中のメディアなし"
                    } else {
                        "Pocket Music Remote"
                    }
                }
                val subText = client.metadata.artist.ifBlank {
                    if (client.connectionStatus == ConnectionStatus.CONNECTED) {
                        client.metadata.album.ifBlank { "待機中" }
                    } else {
                        "タップして端末に接続"
                    }
                }

                views.setTextViewText(R.id.widget_status_badge, statusText)
                views.setTextViewText(R.id.widget_title, titleText)
                views.setTextViewText(R.id.widget_subtitle, subText)

                val bmp = client.artworkBitmap
                if (bmp != null) {
                    views.setImageViewBitmap(R.id.widget_artwork, bmp)
                } else {
                    views.setImageViewResource(R.id.widget_artwork, R.drawable.ic_stat_remote)
                }

                views.setImageViewResource(
                    R.id.widget_btn_play_pause,
                    if (client.playbackState.isPlaying) R.drawable.ic_media_pause else R.drawable.ic_media_play
                )

                views.setOnClickPendingIntent(
                    R.id.widget_btn_prev,
                    broadcastActionPendingIntent(context, ACTION_WIDGET_PREV, 101, piFlags)
                )
                views.setOnClickPendingIntent(
                    R.id.widget_btn_play_pause,
                    broadcastActionPendingIntent(context, ACTION_WIDGET_PLAY_PAUSE, 102, piFlags)
                )
                views.setOnClickPendingIntent(
                    R.id.widget_btn_next,
                    broadcastActionPendingIntent(context, ACTION_WIDGET_NEXT, 103, piFlags)
                )
            }

            return views
        }

        private fun broadcastActionPendingIntent(
            context: Context,
            action: String,
            requestCode: Int,
            flags: Int
        ): PendingIntent {
            val intent = Intent(context, PocketTuneWidgetProvider::class.java).apply {
                this.action = action
            }
            return PendingIntent.getBroadcast(context, requestCode, intent, flags)
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        updateAllWidgets(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val app = context.applicationContext as? PocketTuneApp ?: return
        val cmd = when (intent.action) {
            ACTION_WIDGET_PREV -> BleCommand(cmd = BleCommand.PREV)
            ACTION_WIDGET_PLAY_PAUSE -> BleCommand(cmd = BleCommand.PLAY_PAUSE)
            ACTION_WIDGET_NEXT -> BleCommand(cmd = BleCommand.NEXT)
            else -> null
        }
        if (cmd != null) {
            app.container.bleClientManager.sendCommand(cmd)
        }
    }
}
