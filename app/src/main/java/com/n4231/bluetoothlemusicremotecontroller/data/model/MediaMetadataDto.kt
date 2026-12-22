package com.n4231.bluetoothlemusicremotecontroller.data.model

import kotlinx.serialization.Serializable

@Serializable
data class MediaMetadataDto(
    val trackId: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val hasArtwork: Boolean = false
)
