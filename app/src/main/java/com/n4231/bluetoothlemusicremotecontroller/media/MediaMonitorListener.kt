package com.n4231.bluetoothlemusicremotecontroller.media

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.n4231.bluetoothlemusicremotecontroller.ble.ArtworkCodec
import com.n4231.bluetoothlemusicremotecontroller.ble.BlePermissionHelper
import com.n4231.bluetoothlemusicremotecontroller.data.model.BleCommand
import com.n4231.bluetoothlemusicremotecontroller.data.model.HistoryTrackItemDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.MediaMetadataDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.PlaybackQueueDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.PlaybackStateDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.QueueTrackItemDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LocalMediaSnapshot(
    val isListenerConnected: Boolean = false,
    val activePackageName: String = "",
    val metadata: MediaMetadataDto = MediaMetadataDto(),
    val playbackState: PlaybackStateDto = PlaybackStateDto(),
    val playbackQueue: PlaybackQueueDto = PlaybackQueueDto(),
    val artworkBitmap: Bitmap? = null
)

/**
 * Tracks active external media sessions (Spotify, YouTube Music, Apple Music, local players, etc.)
 * via NotificationListenerService + MediaSessionManager + MediaControllerCompat,
 * extracts metadata, artwork, shuffle/repeat mode, and playback queue,
 * and executes transport/volume/shuffle/repeat/queue commands.
 */
class MediaMonitorListener : NotificationListenerService() {

    companion object {
        private const val TAG = "MediaMonitorListener"
        private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        private const val MAX_QUEUE_WINDOW = 60
        private const val MAX_HISTORY_ITEMS = 15

        private val _mediaSnapshot = MutableStateFlow(LocalMediaSnapshot())
        val mediaSnapshot: StateFlow<LocalMediaSnapshot> = _mediaSnapshot.asStateFlow()

        private val historyLock = Any()
        private val recentHistory = ArrayDeque<HistoryTrackItemDto>()

        @Volatile
        private var activeInstance: MediaMonitorListener? = null

        var onRefreshAllRequested: (() -> Unit)? = null
        var onQueueRefreshRequested: (() -> Unit)? = null

        fun refreshSessionSnapshot(context: Context) {
            val instance = activeInstance
            if (instance != null) {
                instance.refreshFromSystem()
                return
            }
            val audioManager = context.getSystemService(AUDIO_SERVICE) as? AudioManager
            val vol = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
            val maxVol = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15

            if (BlePermissionHelper.isNotificationListenerEnabled(context)) {
                try {
                    val msm = context.getSystemService(MEDIA_SESSION_SERVICE) as? MediaSessionManager
                    val component = ComponentName(context, MediaMonitorListener::class.java)
                    val controller = selectBestController(msm?.getActiveSessions(component), context.packageName)
                    if (controller != null) {
                        val (meta, art) = extractMetadata(controller.metadata)
                        recordTrackHistory(meta)
                        val (shuffle, repeat) = resolveShuffleAndRepeat(null, controller.playbackState)
                        val pb = extractPlaybackState(controller.playbackState, vol, maxVol, shuffle, repeat)
                        val queueDto = extractQueueDto(context, controller, meta)
                        _mediaSnapshot.update {
                            it.copy(
                                activePackageName = controller.packageName ?: "",
                                metadata = meta,
                                playbackState = pb,
                                playbackQueue = queueDto,
                                artworkBitmap = art
                            )
                        }
                        return
                    }
                } catch (e: SecurityException) {
                    Log.w(TAG, "SecurityException querying MediaSessionManager", e)
                }
            }

            _mediaSnapshot.update {
                it.copy(
                    playbackState = it.playbackState.copy(
                        volume = vol,
                        maxVolume = maxVol,
                        timestamp = System.currentTimeMillis()
                    )
                )
            }
        }

        fun executeCommand(context: Context, command: BleCommand) {
            val audioManager = context.getSystemService(AUDIO_SERVICE) as? AudioManager
            val controller = resolveCurrentController(context)
            val compat = activeInstance?.activeCompatController

            when (command.cmd) {
                BleCommand.PLAY_PAUSE -> {
                    if (controller != null) {
                        val pbState = controller.playbackState?.state
                        if (pbState == PlaybackState.STATE_PLAYING ||
                            pbState == PlaybackState.STATE_BUFFERING
                        ) {
                            controller.transportControls.pause()
                        } else {
                            controller.transportControls.play()
                        }
                    } else {
                        dispatchMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                    }
                    activeInstance?.scheduleDelayedPlaybackRefresh()
                }
                BleCommand.PLAY -> {
                    if (controller != null) {
                        controller.transportControls.play()
                    } else {
                        dispatchMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_PLAY)
                    }
                    activeInstance?.scheduleDelayedPlaybackRefresh()
                }
                BleCommand.PAUSE -> {
                    if (controller != null) {
                        controller.transportControls.pause()
                    } else {
                        dispatchMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_PAUSE)
                    }
                    activeInstance?.scheduleDelayedPlaybackRefresh()
                }
                BleCommand.NEXT -> {
                    if (controller != null) {
                        controller.transportControls.skipToNext()
                    } else {
                        dispatchMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_NEXT)
                    }
                    activeInstance?.scheduleDelayedFullRefresh()
                }
                BleCommand.PREV -> {
                    if (controller != null) {
                        controller.transportControls.skipToPrevious()
                    } else {
                        dispatchMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                    }
                    activeInstance?.scheduleDelayedFullRefresh()
                }
                BleCommand.SEEK_TO -> {
                    val pos = command.positionMs ?: return
                    val duration = _mediaSnapshot.value.metadata.durationMs
                    val safePos = if (duration > 1500L && pos >= duration - 800L) {
                        duration - 1000L
                    } else {
                        pos.coerceAtLeast(0L)
                    }
                    controller?.transportControls?.seekTo(safePos)
                    activeInstance?.publishCurrentPlaybackState()
                }
                BleCommand.SHUFFLE_TOGGLE -> {
                    executeShuffleToggle(controller, compat, command.mode)
                }
                BleCommand.REPEAT_CYCLE -> {
                    executeRepeatCycle(controller, compat, command.mode)
                }
                BleCommand.SKIP_TO_QUEUE_ITEM -> {
                    val queueId = command.queueId ?: return
                    try {
                        controller?.transportControls?.skipToQueueItem(queueId)
                    } catch (e: Exception) {
                        Log.w(TAG, "skipToQueueItem($queueId) failed", e)
                    }
                }
                BleCommand.REQUEST_QUEUE -> {
                    refreshSessionSnapshot(context)
                    onQueueRefreshRequested?.invoke()
                }
                BleCommand.VOL_UP -> {
                    audioManager?.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_RAISE,
                        0
                    )
                    refreshVolumeOnly(context)
                }
                BleCommand.VOL_DOWN -> {
                    audioManager?.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_LOWER,
                        0
                    )
                    refreshVolumeOnly(context)
                }
                BleCommand.VOL_SET -> {
                    val target = command.value ?: return
                    if (audioManager != null) {
                        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        audioManager.setStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            target.coerceIn(0, max),
                            0
                        )
                    }
                    refreshVolumeOnly(context)
                }
                BleCommand.REFRESH_ALL -> {
                    refreshSessionSnapshot(context)
                    onRefreshAllRequested?.invoke()
                }
            }
        }

        private fun executeShuffleToggle(
            controller: MediaController?,
            compat: MediaControllerCompat?,
            requestedMode: String?
        ) {
            val currentShuffle = _mediaSnapshot.value.playbackState.shuffleMode
            val targetMode = requestedMode ?: if (currentShuffle == PlaybackStateDto.SHUFFLE_ON) {
                PlaybackStateDto.SHUFFLE_OFF
            } else {
                PlaybackStateDto.SHUFFLE_ON
            }
            val compatMode = if (targetMode == PlaybackStateDto.SHUFFLE_ON) {
                PlaybackStateCompat.SHUFFLE_MODE_ALL
            } else {
                PlaybackStateCompat.SHUFFLE_MODE_NONE
            }

            var handled = false
            // 1. Standard AndroidX MediaSessionCompat / Media3 setShuffleMode
            if (compat != null && compat.isSessionReady) {
                try {
                    compat.transportControls.setShuffleMode(compatMode)
                    handled = true
                } catch (e: Exception) {
                    Log.w(TAG, "MediaControllerCompat.setShuffleMode failed", e)
                }
            }

            // 2. Fallback for apps exposing Shuffle via PlaybackState.CustomAction (e.g. Spotify)
            if (controller != null) {
                val customAction = findCustomAction(controller.playbackState, "shuffle")
                if (customAction != null && (!handled || compat?.shuffleMode == PlaybackStateCompat.SHUFFLE_MODE_INVALID)) {
                    try {
                        controller.transportControls.sendCustomAction(customAction, customAction.extras)
                        handled = true
                    } catch (e: Exception) {
                        Log.w(TAG, "sendCustomAction(shuffle) failed", e)
                    }
                }
            }

            if (handled) {
                activeInstance?.scheduleDelayedPlaybackRefresh()
            }
        }

        private fun executeRepeatCycle(
            controller: MediaController?,
            compat: MediaControllerCompat?,
            requestedMode: String?
        ) {
            val currentRepeat = _mediaSnapshot.value.playbackState.repeatMode
            val targetMode = requestedMode ?: PlaybackStateDto.nextRepeatMode(currentRepeat)
            val compatMode = when (targetMode) {
                PlaybackStateDto.REPEAT_ALL -> PlaybackStateCompat.REPEAT_MODE_ALL
                PlaybackStateDto.REPEAT_ONE -> PlaybackStateCompat.REPEAT_MODE_ONE
                else -> PlaybackStateCompat.REPEAT_MODE_NONE
            }

            var handled = false
            // 1. Standard AndroidX MediaSessionCompat / Media3 setRepeatMode
            if (compat != null && compat.isSessionReady) {
                try {
                    compat.transportControls.setRepeatMode(compatMode)
                    handled = true
                } catch (e: Exception) {
                    Log.w(TAG, "MediaControllerCompat.setRepeatMode failed", e)
                }
            }

            // 2. Fallback for apps exposing Repeat via PlaybackState.CustomAction
            if (controller != null) {
                val customAction = findCustomAction(controller.playbackState, "repeat")
                if (customAction != null && (!handled || compat?.repeatMode == PlaybackStateCompat.REPEAT_MODE_INVALID)) {
                    try {
                        controller.transportControls.sendCustomAction(customAction, customAction.extras)
                        handled = true
                    } catch (e: Exception) {
                        Log.w(TAG, "sendCustomAction(repeat) failed", e)
                    }
                }
            }

            if (handled) {
                activeInstance?.scheduleDelayedPlaybackRefresh()
            }
        }

        private fun findCustomAction(
            pb: PlaybackState?,
            keyword: String
        ): PlaybackState.CustomAction? {
            val actions = pb?.customActions ?: return null
            return actions.firstOrNull { ca ->
                ca.action.contains(keyword, ignoreCase = true) ||
                    ca.name.toString().contains(keyword, ignoreCase = true)
            }
        }

        private fun resolveShuffleAndRepeat(
            compat: MediaControllerCompat?,
            pb: PlaybackState?
        ): Pair<String, String> {
            // Shuffle resolution
            val compatShuffle = if (compat != null && compat.isSessionReady) {
                try {
                    compat.shuffleMode
                } catch (_: Exception) {
                    PlaybackStateCompat.SHUFFLE_MODE_INVALID
                }
            } else {
                PlaybackStateCompat.SHUFFLE_MODE_INVALID
            }

            val shuffleStr = when (compatShuffle) {
                PlaybackStateCompat.SHUFFLE_MODE_ALL,
                PlaybackStateCompat.SHUFFLE_MODE_GROUP -> PlaybackStateDto.SHUFFLE_ON
                PlaybackStateCompat.SHUFFLE_MODE_NONE -> PlaybackStateDto.SHUFFLE_OFF
                else -> inferShuffleFromCustomActions(pb)
            }

            // Repeat resolution
            val compatRepeat = if (compat != null && compat.isSessionReady) {
                try {
                    compat.repeatMode
                } catch (_: Exception) {
                    PlaybackStateCompat.REPEAT_MODE_INVALID
                }
            } else {
                PlaybackStateCompat.REPEAT_MODE_INVALID
            }

            val repeatStr = when (compatRepeat) {
                PlaybackStateCompat.REPEAT_MODE_ONE -> PlaybackStateDto.REPEAT_ONE
                PlaybackStateCompat.REPEAT_MODE_ALL,
                PlaybackStateCompat.REPEAT_MODE_GROUP -> PlaybackStateDto.REPEAT_ALL
                PlaybackStateCompat.REPEAT_MODE_NONE -> PlaybackStateDto.REPEAT_OFF
                else -> inferRepeatFromCustomActions(pb)
            }

            return shuffleStr to repeatStr
        }

        private fun inferShuffleFromCustomActions(pb: PlaybackState?): String {
            val action = findCustomAction(pb, "shuffle") ?: return PlaybackStateDto.SHUFFLE_OFF
            val key = "${action.action} ${action.name}".lowercase(Locale.US)
            // E.g. "TURN_SHUFFLE_OFF" or "DISABLE_SHUFFLE" means shuffle is currently ON
            return if (key.contains("off") || key.contains("disable") || key.contains("active")) {
                PlaybackStateDto.SHUFFLE_ON
            } else {
                PlaybackStateDto.SHUFFLE_OFF
            }
        }

        private fun inferRepeatFromCustomActions(pb: PlaybackState?): String {
            val action = findCustomAction(pb, "repeat") ?: return PlaybackStateDto.REPEAT_OFF
            val key = "${action.action} ${action.name}".lowercase(Locale.US)
            return when {
                key.contains("repeat_off") || key.contains("turn_repeat_off") -> PlaybackStateDto.REPEAT_ONE
                key.contains("repeat_one") || key.contains("repeat_track") -> PlaybackStateDto.REPEAT_ALL
                else -> PlaybackStateDto.REPEAT_OFF
            }
        }

        private fun recordTrackHistory(meta: MediaMetadataDto) {
            if (meta.title.isBlank() || meta.trackId.isBlank()) return
            synchronized(historyLock) {
                if (recentHistory.firstOrNull()?.trackId == meta.trackId) return
                val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                recentHistory.addFirst(
                    HistoryTrackItemDto(
                        trackId = meta.trackId,
                        title = meta.title.take(64),
                        artist = meta.artist.take(48),
                        album = meta.album.take(48),
                        playedAtLabel = timeStr
                    )
                )
                while (recentHistory.size > MAX_HISTORY_ITEMS) {
                    recentHistory.removeLast()
                }
            }
        }

        private fun snapshotHistory(): List<HistoryTrackItemDto> {
            synchronized(historyLock) {
                return recentHistory.toList()
            }
        }

        private fun resolveAppDisplayName(context: Context, packageName: String?): String {
            if (packageName.isNullOrBlank()) return ""
            return try {
                val pm = context.packageManager
                val appInfo = pm.getApplicationInfo(packageName, 0)
                pm.getApplicationLabel(appInfo).toString()
            } catch (_: Exception) {
                packageName.substringAfterLast('.')
            }
        }

        private fun extractQueueDto(
            context: Context,
            controller: MediaController?,
            currentMeta: MediaMetadataDto
        ): PlaybackQueueDto {
            val history = snapshotHistory()
            if (controller == null) {
                return PlaybackQueueDto(historyItems = history)
            }

            val appName = resolveAppDisplayName(context, controller.packageName)
            val queueTitle = controller.queueTitle?.toString()?.trim().orEmpty()
            val rawQueue = try {
                controller.queue.orEmpty()
            } catch (_: Exception) {
                emptyList()
            }

            if (rawQueue.isEmpty()) {
                return PlaybackQueueDto(
                    appName = appName,
                    queueTitle = queueTitle,
                    queueItems = emptyList(),
                    historyItems = history
                )
            }

            val activeQueueId = controller.playbackState?.activeQueueItemId
                ?: MediaSession.QueueItem.UNKNOWN_ID.toLong()

            val activeIndex = rawQueue.indexOfFirst { item ->
                (activeQueueId != MediaSession.QueueItem.UNKNOWN_ID.toLong() && item.queueId == activeQueueId) ||
                    (currentMeta.title.isNotBlank() &&
                        item.description.title?.toString()?.trim() == currentMeta.title.trim())
            }

            val startIdx = if (activeIndex >= 0) {
                (activeIndex - 5).coerceAtLeast(0)
            } else {
                0
            }
            val endIdx = (startIdx + MAX_QUEUE_WINDOW).coerceAtMost(rawQueue.size)
            val windowed = rawQueue.subList(startIdx, endIdx).mapIndexed { idx, item ->
                val globalIndex = startIdx + idx
                val desc = item.description
                val title = desc.title?.toString()?.trim().orEmpty().take(64)
                val artist = desc.subtitle?.toString()?.trim().orEmpty().take(48)
                QueueTrackItemDto(
                    queueId = item.queueId,
                    title = title.ifBlank { "トラック ${globalIndex + 1}" },
                    artist = artist,
                    isCurrent = (globalIndex == activeIndex)
                )
            }

            return PlaybackQueueDto(
                appName = appName,
                queueTitle = queueTitle,
                totalQueueSize = rawQueue.size,
                windowStartIndex = startIdx,
                queueItems = windowed,
                historyItems = history
            )
        }

        private fun resolveCurrentController(context: Context): MediaController? {
            activeInstance?.activeController?.let { return it }
            if (!BlePermissionHelper.isNotificationListenerEnabled(context)) return null
            return try {
                val msm = context.getSystemService(MEDIA_SESSION_SERVICE) as? MediaSessionManager
                val component = ComponentName(context, MediaMonitorListener::class.java)
                selectBestController(msm?.getActiveSessions(component), context.packageName)
            } catch (_: Exception) {
                null
            }
        }

        private fun refreshVolumeOnly(context: Context) {
            val instance = activeInstance
            if (instance != null) {
                instance.publishCurrentPlaybackState()
                return
            }
            val am = context.getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
            val vol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            _mediaSnapshot.update {
                it.copy(
                    playbackState = it.playbackState.copy(
                        volume = vol,
                        maxVolume = maxVol,
                        timestamp = System.currentTimeMillis()
                    )
                )
            }
        }

        private fun dispatchMediaKey(audioManager: AudioManager?, keyCode: Int) {
            if (audioManager == null) return
            val now = SystemClock.uptimeMillis()
            audioManager.dispatchMediaKeyEvent(
                KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
            )
            audioManager.dispatchMediaKeyEvent(
                KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)
            )
        }

        private fun selectBestController(
            controllers: List<MediaController>?,
            selfPackageName: String? = null
        ): MediaController? {
            if (controllers.isNullOrEmpty()) return null
            val filtered = if (!selfPackageName.isNullOrBlank()) {
                controllers.filterNot { it.packageName == selfPackageName }
            } else {
                controllers
            }
            if (filtered.isEmpty()) return null
            return filtered.firstOrNull {
                it.playbackState?.state == PlaybackState.STATE_PLAYING
            } ?: filtered.firstOrNull()
        }

        private fun extractMetadata(meta: MediaMetadata?): Pair<MediaMetadataDto, Bitmap?> {
            if (meta == null) {
                return MediaMetadataDto() to null
            }
            val title = meta.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: ""
            val artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                ?: ""
            val album = meta.getString(MediaMetadata.METADATA_KEY_ALBUM)
                ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION)
                ?: ""
            val duration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0L)

            val bitmap = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

            val trackId = ArtworkCodec.computeTrackId(title, artist, album)
            val dto = MediaMetadataDto(
                trackId = trackId,
                title = title,
                artist = artist,
                album = album,
                durationMs = duration,
                hasArtwork = bitmap != null && trackId.isNotBlank()
            )
            return dto to bitmap
        }

        private fun extractPlaybackState(
            pb: PlaybackState?,
            volume: Int,
            maxVolume: Int,
            shuffleMode: String,
            repeatMode: String
        ): PlaybackStateDto {
            if (pb == null) {
                return PlaybackStateDto(
                    state = PlaybackStateDto.STATE_NONE,
                    positionMs = 0L,
                    volume = volume,
                    maxVolume = maxVolume,
                    timestamp = System.currentTimeMillis(),
                    shuffleMode = shuffleMode,
                    repeatMode = repeatMode
                )
            }

            val mappedState = when (pb.state) {
                PlaybackState.STATE_PLAYING -> PlaybackStateDto.STATE_PLAYING

                PlaybackState.STATE_PAUSED,
                PlaybackState.STATE_BUFFERING,
                PlaybackState.STATE_CONNECTING,
                PlaybackState.STATE_FAST_FORWARDING,
                PlaybackState.STATE_REWINDING -> PlaybackStateDto.STATE_PAUSED

                PlaybackState.STATE_STOPPED,
                PlaybackState.STATE_ERROR -> PlaybackStateDto.STATE_STOPPED

                else -> PlaybackStateDto.STATE_NONE
            }

            val rawPos = pb.position.coerceAtLeast(0L)
            val extrapolatedPos = if (
                pb.state == PlaybackState.STATE_PLAYING &&
                pb.lastPositionUpdateTime > 0L
            ) {
                val elapsed = (SystemClock.elapsedRealtime() - pb.lastPositionUpdateTime)
                    .coerceAtLeast(0L)
                val speed = if (pb.playbackSpeed > 0f) pb.playbackSpeed else 1f
                (rawPos + (elapsed * speed).toLong()).coerceAtLeast(0L)
            } else {
                rawPos
            }

            return PlaybackStateDto(
                state = mappedState,
                positionMs = extrapolatedPos,
                volume = volume,
                maxVolume = maxVolume,
                timestamp = System.currentTimeMillis(),
                shuffleMode = shuffleMode,
                repeatMode = repeatMode
            )
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var mediaSessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null
    private var activeCompatController: MediaControllerCompat? = null
    private var volumeReceiverRegistered = false

    private val sessionListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        updateActiveController(selectBestController(controllers, packageName))
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            publishCurrentMetadataAndQueue(metadata)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            publishCurrentPlaybackState(state)
            publishQueueOnly()
            if (state?.state == PlaybackState.STATE_STOPPED ||
                state?.state == PlaybackState.STATE_NONE
            ) {
                recheckActiveSessions()
            }
        }

        override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) {
            publishQueueOnly()
        }

        override fun onQueueTitleChanged(title: CharSequence?) {
            publishQueueOnly()
        }

        override fun onSessionDestroyed() {
            recheckActiveSessions()
        }
    }

    private val compatCallback = object : MediaControllerCompat.Callback() {
        override fun onSessionReady() {
            publishCurrentPlaybackState()
        }

        override fun onShuffleModeChanged(shuffleMode: Int) {
            publishCurrentPlaybackState()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            publishCurrentPlaybackState()
        }
    }

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_VOLUME_CHANGED) {
                publishCurrentPlaybackState()
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = this
        _mediaSnapshot.update { it.copy(isListenerConnected = true) }
        registerVolumeReceiver()
        setupMediaSessionTracking()
    }

    override fun onListenerDisconnected() {
        teardownMediaSessionTracking()
        unregisterVolumeReceiver()
        if (activeInstance === this) {
            activeInstance = null
        }
        _mediaSnapshot.update { it.copy(isListenerConnected = false) }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        teardownMediaSessionTracking()
        unregisterVolumeReceiver()
        if (activeInstance === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    private fun setupMediaSessionTracking() {
        try {
            val msm = getSystemService(MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
            mediaSessionManager = msm
            val component = ComponentName(this, MediaMonitorListener::class.java)
            msm.addOnActiveSessionsChangedListener(sessionListener, component, mainHandler)
            val currentSessions = msm.getActiveSessions(component)
            updateActiveController(selectBestController(currentSessions, packageName))
        } catch (e: SecurityException) {
            Log.w(TAG, "NotificationListener lacks permission for MediaSessionManager", e)
        } catch (e: Exception) {
            Log.e(TAG, "Error setting up MediaSessionManager listener", e)
        }
    }

    private fun teardownMediaSessionTracking() {
        try {
            mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionListener)
        } catch (_: Exception) {
        }
        try {
            activeController?.unregisterCallback(controllerCallback)
        } catch (_: Exception) {
        }
        try {
            activeCompatController?.unregisterCallback(compatCallback)
        } catch (_: Exception) {
        }
        activeController = null
        activeCompatController = null
        mediaSessionManager = null
    }

    private fun refreshFromSystem() {
        recheckActiveSessions()
        publishCurrentMetadataAndQueue(activeController?.metadata)
        publishCurrentPlaybackState(activeController?.playbackState)
    }

    private fun scheduleDelayedPlaybackRefresh() {
        mainHandler.post { publishCurrentPlaybackState() }
        mainHandler.postDelayed({ publishCurrentPlaybackState() }, 250L)
    }

    private fun scheduleDelayedFullRefresh() {
        mainHandler.postDelayed({
            publishCurrentMetadataAndQueue(activeController?.metadata)
            publishCurrentPlaybackState(activeController?.playbackState)
        }, 250L)
    }

    private fun recheckActiveSessions() {
        try {
            val msm = mediaSessionManager ?: return
            val component = ComponentName(this, MediaMonitorListener::class.java)
            val sessions = msm.getActiveSessions(component)
            updateActiveController(selectBestController(sessions, packageName))
        } catch (_: Exception) {
        }
    }

    private fun updateActiveController(controller: MediaController?) {
        if (activeController?.sessionToken == controller?.sessionToken && controller != null) {
            publishCurrentMetadataAndQueue(controller.metadata)
            publishCurrentPlaybackState(controller.playbackState)
            return
        }

        try {
            activeController?.unregisterCallback(controllerCallback)
        } catch (_: Exception) {
        }
        try {
            activeCompatController?.unregisterCallback(compatCallback)
        } catch (_: Exception) {
        }

        activeController = controller
        activeCompatController = null

        if (controller != null) {
            try {
                controller.registerCallback(controllerCallback, mainHandler)
            } catch (e: Exception) {
                Log.w(TAG, "Failed registering MediaController.Callback", e)
            }

            try {
                val compatToken = MediaSessionCompat.Token.fromToken(controller.sessionToken)
                val compat = MediaControllerCompat(this, compatToken)
                compat.registerCallback(compatCallback, mainHandler)
                activeCompatController = compat
            } catch (e: Exception) {
                Log.w(TAG, "Failed attaching MediaControllerCompat for shuffle/repeat", e)
            }
        }

        publishCurrentMetadataAndQueue(controller?.metadata)
        publishCurrentPlaybackState(controller?.playbackState)
    }

    private fun publishCurrentMetadataAndQueue(metadataOverride: MediaMetadata? = activeController?.metadata) {
        val (dto, bitmap) = extractMetadata(metadataOverride)
        recordTrackHistory(dto)
        val pkg = activeController?.packageName ?: ""
        val queueDto = extractQueueDto(this, activeController, dto)
        _mediaSnapshot.update {
            it.copy(
                activePackageName = pkg,
                metadata = dto,
                playbackQueue = queueDto,
                artworkBitmap = bitmap
            )
        }
    }

    private fun publishQueueOnly() {
        val currentMeta = _mediaSnapshot.value.metadata
        val queueDto = extractQueueDto(this, activeController, currentMeta)
        _mediaSnapshot.update {
            it.copy(playbackQueue = queueDto)
        }
    }

    private fun publishCurrentPlaybackState(stateOverride: PlaybackState? = activeController?.playbackState) {
        val am = getSystemService(AUDIO_SERVICE) as? AudioManager
        val vol = am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
        val maxVol = am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15
        val (shuffle, repeat) = resolveShuffleAndRepeat(activeCompatController, stateOverride)
        val dto = extractPlaybackState(stateOverride, vol, maxVol, shuffle, repeat)
        _mediaSnapshot.update {
            it.copy(playbackState = dto)
        }
    }

    private fun registerVolumeReceiver() {
        if (volumeReceiverRegistered) return
        try {
            ContextCompat.registerReceiver(
                this,
                volumeReceiver,
                IntentFilter(ACTION_VOLUME_CHANGED),
                ContextCompat.RECEIVER_EXPORTED
            )
            volumeReceiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Failed registering volume receiver", e)
        }
    }

    private fun unregisterVolumeReceiver() {
        if (!volumeReceiverRegistered) return
        volumeReceiverRegistered = false
        try {
            unregisterReceiver(volumeReceiver)
        } catch (_: Exception) {
        }
    }
}
