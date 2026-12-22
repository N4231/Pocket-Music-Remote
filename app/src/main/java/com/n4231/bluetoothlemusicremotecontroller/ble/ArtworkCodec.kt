package com.n4231.bluetoothlemusicremotecontroller.ble

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Handles album artwork SHA-256 trackId hashing, 160px resizing, WebP/JPEG compression,
 * 8-byte Big-Endian chunk packet framing, reassembly, packet-loss detection, and LRU caching.
 */
object ArtworkCodec {

    const val TARGET_LONG_EDGE_PX = 160
    const val HEADER_SIZE_BYTES = 8

    fun computeTrackId(title: String, artist: String, album: String): String {
        if (title.isBlank() && artist.isBlank() && album.isBlank()) return ""
        val raw = "$title|$artist|$album".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(raw)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    /**
     * Resizes bitmap so its longest side is at most [maxDimensionPx] (160px default)
     * and encodes as lossy WebP (70%) with JPEG (65%) fallback.
     */
    fun encodeBitmap(
        source: Bitmap,
        maxDimensionPx: Int = TARGET_LONG_EDGE_PX
    ): ByteArray {
        val width = source.width
        val height = source.height
        if (width <= 0 || height <= 0) return ByteArray(0)

        val longest = max(width, height)
        val resized = if (longest > maxDimensionPx) {
            val scale = maxDimensionPx.toFloat() / longest.toFloat()
            val targetW = (width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(source, targetW, targetH, true)
        } else {
            source
        }

        val out = ByteArrayOutputStream()
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }

        val encodedOk = resized.compress(format, 70, out)
        if (!encodedOk || out.size() == 0) {
            out.reset()
            resized.compress(Bitmap.CompressFormat.JPEG, 65, out)
        }

        if (resized !== source) {
            resized.recycle()
        }
        return out.toByteArray()
    }

    /**
     * Splits encoded artwork binary into fixed-size packets with an 8-byte Big-Endian header:
     * - Byte 0..1: seqId (UInt16 BE)
     * - Byte 2..3: chunkIndex (UInt16 BE)
     * - Byte 4..5: totalChunks (UInt16 BE)
     * - Byte 6..7: payloadLength (UInt16 BE)
     * - Byte 8..8+N: payload
     */
    fun splitIntoChunks(
        seqId: Int,
        imageBytes: ByteArray,
        mtu: Int
    ): List<ByteArray> {
        if (imageBytes.isEmpty()) return emptyList()
        // Spec 5.4: mtu - 11 bytes (3 bytes ATT header + 8 bytes chunk header). Baseline = 240.
        val maxPayloadSize = (mtu - 11).coerceIn(12, 490)
        val totalChunks = ((imageBytes.size + maxPayloadSize - 1) / maxPayloadSize)
            .coerceAtMost(0xFFFF)

        val packets = ArrayList<ByteArray>(totalChunks)
        var offset = 0
        var index = 0
        while (offset < imageBytes.size && index < totalChunks) {
            val len = minOf(maxPayloadSize, imageBytes.size - offset)
            val buffer = ByteBuffer.allocate(HEADER_SIZE_BYTES + len)
                .order(ByteOrder.BIG_ENDIAN)
            buffer.putShort((seqId and 0xFFFF).toShort())
            buffer.putShort((index and 0xFFFF).toShort())
            buffer.putShort((totalChunks and 0xFFFF).toShort())
            buffer.putShort((len and 0xFFFF).toShort())
            buffer.put(imageBytes, offset, len)
            packets.add(buffer.array())
            offset += len
            index++
        }
        return packets
    }
}

sealed interface ArtworkChunkResult {
    data object Ignored : ArtworkChunkResult
    data class InProgress(
        val seqId: Int,
        val receivedCount: Int,
        val totalChunks: Int,
        val reachedFinalIndex: Boolean
    ) : ArtworkChunkResult
    data class Completed(
        val trackId: String,
        val bitmap: Bitmap
    ) : ArtworkChunkResult
    data class MissingChunks(
        val trackId: String,
        val missingCount: Int
    ) : ArtworkChunkResult
}

/**
 * Thread-safe artwork chunk assembler and in-memory LRU cache for the Controller role.
 */
class ArtworkAssembler(maxCacheEntries: Int = 24) {

    private val lock = Any()
    private val bitmapCache = object : LruCache<String, Bitmap>(maxCacheEntries) {}

    private var expectedTrackId: String = ""
    private var activeSeqId: Int = -1
    private var activeTotalChunks: Int = 0
    private val receivedChunks = HashMap<Int, ByteArray>()

    fun getCached(trackId: String): Bitmap? {
        if (trackId.isBlank()) return null
        synchronized(lock) {
            return bitmapCache.get(trackId)
        }
    }

    fun prepareForTrack(trackId: String): Bitmap? {
        synchronized(lock) {
            if (trackId != expectedTrackId) {
                expectedTrackId = trackId
                activeSeqId = -1
                activeTotalChunks = 0
                receivedChunks.clear()
            }
            return if (trackId.isNotBlank()) bitmapCache.get(trackId) else null
        }
    }

    fun onChunkReceived(packet: ByteArray): ArtworkChunkResult {
        if (packet.size < ArtworkCodec.HEADER_SIZE_BYTES) {
            return ArtworkChunkResult.Ignored
        }

        val buf = ByteBuffer.wrap(packet).order(ByteOrder.BIG_ENDIAN)
        val seqId = buf.short.toInt() and 0xFFFF
        val chunkIndex = buf.short.toInt() and 0xFFFF
        val totalChunks = buf.short.toInt() and 0xFFFF
        val payloadLen = buf.short.toInt() and 0xFFFF

        if (totalChunks <= 0 || chunkIndex >= totalChunks) {
            return ArtworkChunkResult.Ignored
        }
        if (packet.size < ArtworkCodec.HEADER_SIZE_BYTES + payloadLen) {
            return ArtworkChunkResult.Ignored
        }

        val slice = packet.copyOfRange(
            ArtworkCodec.HEADER_SIZE_BYTES,
            ArtworkCodec.HEADER_SIZE_BYTES + payloadLen
        )

        synchronized(lock) {
            if (seqId != activeSeqId) {
                activeSeqId = seqId
                activeTotalChunks = totalChunks
                receivedChunks.clear()
            }
            receivedChunks[chunkIndex] = slice

            if (receivedChunks.size == activeTotalChunks) {
                val totalBytes = receivedChunks.values.sumOf { it.size }
                val combined = ByteArray(totalBytes)
                var pos = 0
                for (i in 0 until activeTotalChunks) {
                    val part = receivedChunks[i]
                        ?: return ArtworkChunkResult.MissingChunks(
                            trackId = expectedTrackId,
                            missingCount = activeTotalChunks - receivedChunks.size
                        )
                    System.arraycopy(part, 0, combined, pos, part.size)
                    pos += part.size
                }

                receivedChunks.clear()
                activeTotalChunks = 0

                val decoded = BitmapFactory.decodeByteArray(combined, 0, combined.size)
                    ?: return ArtworkChunkResult.MissingChunks(expectedTrackId, 1)

                val trackKey = expectedTrackId
                if (trackKey.isNotBlank()) {
                    bitmapCache.put(trackKey, decoded)
                }
                return ArtworkChunkResult.Completed(trackId = trackKey, bitmap = decoded)
            }

            val reachedFinal = (chunkIndex == activeTotalChunks - 1)
            return ArtworkChunkResult.InProgress(
                seqId = seqId,
                receivedCount = receivedChunks.size,
                totalChunks = activeTotalChunks,
                reachedFinalIndex = reachedFinal
            )
        }
    }

    fun hasIncompleteSession(): Pair<Boolean, String> {
        synchronized(lock) {
            val incomplete = activeTotalChunks > 0 && receivedChunks.size in 1 until activeTotalChunks
            return incomplete to expectedTrackId
        }
    }

    fun resetSession() {
        synchronized(lock) {
            activeSeqId = -1
            activeTotalChunks = 0
            receivedChunks.clear()
        }
    }
}
