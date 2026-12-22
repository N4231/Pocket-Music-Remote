package com.n4231.bluetoothlemusicremotecontroller.data.model

import kotlinx.serialization.Serializable

@Serializable
data class QueueTrackItemDto(
    val queueId: Long = -1L,
    val title: String = "",
    val artist: String = "",
    val isCurrent: Boolean = false
)

@Serializable
data class HistoryTrackItemDto(
    val trackId: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val playedAtLabel: String = ""
)

@Serializable
data class PlaybackQueueDto(
    val appName: String = "",
    val queueTitle: String = "",
    val totalQueueSize: Int = 0,
    val windowStartIndex: Int = 0,
    val queueItems: List<QueueTrackItemDto> = emptyList(),
    val historyItems: List<HistoryTrackItemDto> = emptyList()
)

/**
 * Splits and reassembles arbitrary-length UTF-8 JSON payloads for PlaybackQueueDto across BLE packets.
 * Header format (3 bytes): [seqId (UInt8), chunkIndex (UInt8), totalChunks (UInt8)] + payload.
 */
object QueuePacketCodec {
    private const val HEADER_BYTES = 3

    fun split(seqId: Int, jsonBytes: ByteArray, mtu: Int): List<ByteArray> {
        if (jsonBytes.isEmpty()) return emptyList()
        // ATT Notify max payload = mtu - 3; subtract 3-byte chunk header => mtu - 6
        val maxSlice = (mtu - 6).coerceIn(14, 495)
        val total = ((jsonBytes.size + maxSlice - 1) / maxSlice).coerceIn(1, 255)
        val result = ArrayList<ByteArray>(total)
        var offset = 0
        var idx = 0
        while (offset < jsonBytes.size && idx < total) {
            val len = minOf(maxSlice, jsonBytes.size - offset)
            val packet = ByteArray(HEADER_BYTES + len)
            packet[0] = (seqId and 0xFF).toByte()
            packet[1] = (idx and 0xFF).toByte()
            packet[2] = (total and 0xFF).toByte()
            System.arraycopy(jsonBytes, offset, packet, HEADER_BYTES, len)
            result.add(packet)
            offset += len
            idx++
        }
        return result
    }
}

class QueuePacketAssembler {
    private val lock = Any()
    private var activeSeqId = -1
    private var activeTotal = 0
    private val parts = HashMap<Int, ByteArray>()

    fun onPacket(packet: ByteArray): ByteArray? {
        if (packet.size <= 3) return null
        val seqId = packet[0].toInt() and 0xFF
        val idx = packet[1].toInt() and 0xFF
        val total = packet[2].toInt() and 0xFF
        if (total <= 0 || idx >= total) return null

        val slice = packet.copyOfRange(3, packet.size)
        synchronized(lock) {
            if (seqId != activeSeqId) {
                activeSeqId = seqId
                activeTotal = total
                parts.clear()
            }
            parts[idx] = slice
            if (parts.size == activeTotal) {
                val totalLen = parts.values.sumOf { it.size }
                val combined = ByteArray(totalLen)
                var pos = 0
                for (i in 0 until activeTotal) {
                    val p = parts[i] ?: return null
                    System.arraycopy(p, 0, combined, pos, p.size)
                    pos += p.size
                }
                parts.clear()
                activeTotal = 0
                return combined
            }
            return null
        }
    }

    fun reset() {
        synchronized(lock) {
            activeSeqId = -1
            activeTotal = 0
            parts.clear()
        }
    }
}
