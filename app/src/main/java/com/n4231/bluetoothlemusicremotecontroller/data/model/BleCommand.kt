package com.n4231.bluetoothlemusicremotecontroller.data.model

import kotlinx.serialization.Serializable

@Serializable
data class BleCommand(
    val cmd: String,
    val value: Int? = null,
    val positionMs: Long? = null,
    val queueId: Long? = null,
    val mode: String? = null
) {
    companion object {
        const val PLAY_PAUSE = "play_pause"
        const val PLAY = "play"
        const val PAUSE = "pause"
        const val NEXT = "next"
        const val PREV = "prev"
        const val VOL_UP = "vol_up"
        const val VOL_DOWN = "vol_down"
        const val VOL_SET = "vol_set"
        const val SEEK_TO = "seek_to"
        const val SHUFFLE_TOGGLE = "shuffle_toggle"
        const val REPEAT_CYCLE = "repeat_cycle"
        const val SKIP_TO_QUEUE_ITEM = "skip_to_queue_item"
        const val REQUEST_QUEUE = "request_queue"
        const val REFRESH_ALL = "refresh_all"
        const val HELLO_CONTROLLER = "hello_controller"
    }
}

@Serializable
data class ArtworkControlDto(
    val action: String = ACTION_REQUEST_ARTWORK,
    val trackId: String = ""
) {
    companion object {
        const val ACTION_REQUEST_ARTWORK = "request_artwork"
    }
}
