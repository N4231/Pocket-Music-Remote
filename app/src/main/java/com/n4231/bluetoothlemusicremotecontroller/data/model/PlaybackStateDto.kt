package com.n4231.bluetoothlemusicremotecontroller.data.model

import kotlinx.serialization.Serializable

@Serializable
data class PlaybackStateDto(
    val state: String = STATE_NONE,
    val positionMs: Long = 0L,
    val volume: Int = 0,
    val maxVolume: Int = 15,
    val timestamp: Long = 0L,
    val shuffleMode: String = SHUFFLE_OFF,
    val repeatMode: String = REPEAT_OFF
) {
    val isPlaying: Boolean
        get() = state == STATE_PLAYING

    val isShuffleEnabled: Boolean
        get() = shuffleMode == SHUFFLE_ON

    companion object {
        const val STATE_PLAYING = "playing"
        const val STATE_PAUSED = "paused"
        const val STATE_STOPPED = "stopped"
        const val STATE_NONE = "none"

        const val SHUFFLE_OFF = "off"
        const val SHUFFLE_ON = "on"

        const val REPEAT_OFF = "off"
        const val REPEAT_ALL = "all"
        const val REPEAT_ONE = "one"

        fun nextRepeatMode(current: String): String {
            return when (current) {
                REPEAT_OFF -> REPEAT_ALL
                REPEAT_ALL -> REPEAT_ONE
                else -> REPEAT_OFF
            }
        }
    }
}
