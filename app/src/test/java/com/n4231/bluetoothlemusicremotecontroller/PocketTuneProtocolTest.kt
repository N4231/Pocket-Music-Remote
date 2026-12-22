package com.n4231.bluetoothlemusicremotecontroller

import com.n4231.bluetoothlemusicremotecontroller.ble.ArtworkCodec
import com.n4231.bluetoothlemusicremotecontroller.ble.BleConstants
import com.n4231.bluetoothlemusicremotecontroller.ble.BleOperationQueue
import com.n4231.bluetoothlemusicremotecontroller.data.model.AudioOutputInfo
import com.n4231.bluetoothlemusicremotecontroller.data.model.BleCommand
import com.n4231.bluetoothlemusicremotecontroller.data.model.HistoryTrackItemDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.MediaMetadataDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.PlaybackQueueDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.PlaybackStateDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.QueuePacketAssembler
import com.n4231.bluetoothlemusicremotecontroller.data.model.QueuePacketCodec
import com.n4231.bluetoothlemusicremotecontroller.data.model.QueueTrackItemDto
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections

class PocketTuneProtocolTest {

    @Test
    fun trackId_sha256_isDeterministicAndHex64() {
        val id1 = ArtworkCodec.computeTrackId("Nightfall", "Pocket Orchestra", "Blue Hour")
        val id2 = ArtworkCodec.computeTrackId("Nightfall", "Pocket Orchestra", "Blue Hour")
        val emptyId = ArtworkCodec.computeTrackId("", "", "")

        assertEquals(64, id1.length)
        assertEquals(id1, id2)
        assertEquals("", emptyId)
    }

    @Test
    fun splitIntoChunks_bigEndianHeaderAndPayloadRoundTrip() {
        val rawPayload = ByteArray(600) { (it % 251).toByte() }
        val chunks = ArtworkCodec.splitIntoChunks(seqId = 42, imageBytes = rawPayload, mtu = 251)

        // mtu=251 -> maxPayload = 240 -> 600 bytes splits into 3 chunks (240 + 240 + 120)
        assertEquals(3, chunks.size)

        val reassembled = ByteArray(rawPayload.size)
        var offset = 0
        chunks.forEachIndexed { idx, packet ->
            val buf = ByteBuffer.wrap(packet).order(ByteOrder.BIG_ENDIAN)
            val seqId = buf.short.toInt() and 0xFFFF
            val chunkIdx = buf.short.toInt() and 0xFFFF
            val total = buf.short.toInt() and 0xFFFF
            val len = buf.short.toInt() and 0xFFFF

            assertEquals(42, seqId)
            assertEquals(idx, chunkIdx)
            assertEquals(3, total)
            assertEquals(packet.size - 8, len)

            buf.get(reassembled, offset, len)
            offset += len
        }
        assertArrayEquals(rawPayload, reassembled)
    }

    @Test
    fun jsonDtos_serializeAndDeserializeCleanly() {
        val cmdJson = BleConstants.json.encodeToString(
            BleCommand.serializer(),
            BleCommand(cmd = BleCommand.SKIP_TO_QUEUE_ITEM, queueId = 1042L)
        )
        val decodedCmd = BleConstants.json.decodeFromString<BleCommand>(cmdJson)
        assertEquals(BleCommand.SKIP_TO_QUEUE_ITEM, decodedCmd.cmd)
        assertEquals(1042L, decodedCmd.queueId)

        val meta = MediaMetadataDto(
            trackId = "abc123",
            title = "テスト楽曲",
            artist = "アーティスト",
            album = "アルバム",
            durationMs = 240_000L,
            hasArtwork = true
        )
        val metaJson = BleConstants.json.encodeToString(MediaMetadataDto.serializer(), meta)
        assertEquals(meta, BleConstants.json.decodeFromString<MediaMetadataDto>(metaJson))

        val pb = PlaybackStateDto(
            state = PlaybackStateDto.STATE_PLAYING,
            positionMs = 62_000L,
            volume = 8,
            maxVolume = 15,
            timestamp = 1766047704000L,
            shuffleMode = PlaybackStateDto.SHUFFLE_ON,
            repeatMode = PlaybackStateDto.REPEAT_ONE
        )
        val pbJson = BleConstants.json.encodeToString(PlaybackStateDto.serializer(), pb)
        val decodedPb = BleConstants.json.decodeFromString<PlaybackStateDto>(pbJson)
        assertTrue(decodedPb.isPlaying)
        assertTrue(decodedPb.isShuffleEnabled)
        assertEquals(PlaybackStateDto.REPEAT_ONE, decodedPb.repeatMode)
        assertEquals(PlaybackStateDto.REPEAT_ALL, PlaybackStateDto.nextRepeatMode(PlaybackStateDto.REPEAT_OFF))
        assertEquals(PlaybackStateDto.REPEAT_ONE, PlaybackStateDto.nextRepeatMode(PlaybackStateDto.REPEAT_ALL))
        assertEquals(PlaybackStateDto.REPEAT_OFF, PlaybackStateDto.nextRepeatMode(PlaybackStateDto.REPEAT_ONE))

        val shuffleCmdJson = BleConstants.json.encodeToString(
            BleCommand.serializer(),
            BleCommand(cmd = BleCommand.SHUFFLE_TOGGLE, mode = PlaybackStateDto.SHUFFLE_ON)
        )
        val decodedShuffleCmd = BleConstants.json.decodeFromString<BleCommand>(shuffleCmdJson)
        assertEquals(BleCommand.SHUFFLE_TOGGLE, decodedShuffleCmd.cmd)
        assertEquals(PlaybackStateDto.SHUFFLE_ON, decodedShuffleCmd.mode)

        val audio = AudioOutputInfo(
            type = AudioOutputInfo.TYPE_BLUETOOTH,
            name = "Galaxy Buds3 Pro",
            battery = 85,
            addressSuffix = "A1:B2"
        )
        val audioJson = BleConstants.json.encodeToString(AudioOutputInfo.serializer(), audio)
        assertEquals(audio, BleConstants.json.decodeFromString<AudioOutputInfo>(audioJson))
    }

    @Test
    fun queuePacketCodec_splitsAndReassemblesEvenWithSmallMtu() {
        val dto = PlaybackQueueDto(
            appName = "YouTube Music",
            queueTitle = "お気に入りミックス",
            queueItems = (1..12).map { idx ->
                QueueTrackItemDto(
                    queueId = idx.toLong(),
                    title = "日本語トラックタイトル #$idx",
                    artist = "Pocket Artist",
                    isCurrent = (idx == 3)
                )
            },
            historyItems = listOf(
                HistoryTrackItemDto(
                    trackId = "hash1",
                    title = "前の曲",
                    artist = "Pocket Artist",
                    album = "Album 1",
                    playedAtLabel = "19:20"
                )
            )
        )
        val jsonBytes = BleConstants.json
            .encodeToString(PlaybackQueueDto.serializer(), dto)
            .toByteArray(Charsets.UTF_8)

        // Simulate constrained MTU=23 (14-byte payload per packet)
        val packets = QueuePacketCodec.split(seqId = 7, jsonBytes = jsonBytes, mtu = 23)
        assertTrue(packets.size > 5)

        val assembler = QueuePacketAssembler()
        var reconstructed: ByteArray? = null
        packets.forEachIndexed { index, packet ->
            val res = assembler.onPacket(packet)
            if (index < packets.lastIndex) {
                assertNull(res)
            } else {
                reconstructed = res
            }
        }

        assertNotNull(reconstructed)
        val decoded = BleConstants.json.decodeFromString<PlaybackQueueDto>(
            reconstructed!!.toString(Charsets.UTF_8)
        )
        assertEquals(dto, decoded)
    }

    @Test
    fun bleOperationQueue_highPriorityPreemptsLowPriorityChunks() = runBlocking {
        val queue = BleOperationQueue("TestQueue")
        val executionOrder = Collections.synchronizedList(mutableListOf<String>())

        val low1 = async {
            queue.enqueueLowPriority("chunk-0") {
                executionOrder.add("chunk-0")
                true
            }
        }
        delay(20L)

        val low2 = async {
            queue.enqueueLowPriority("chunk-1") {
                executionOrder.add("chunk-1")
                queue.onOperationCallback(true)
                true
            }
        }
        val highCmd = async {
            queue.enqueueHighPriority("cmd:play_pause") {
                executionOrder.add("cmd:play_pause")
                queue.onOperationCallback(true)
                true
            }
        }

        delay(20L)
        queue.onOperationCallback(true)

        assertTrue(low1.await())
        assertTrue(highCmd.await())
        assertTrue(low2.await())

        assertEquals(listOf("chunk-0", "cmd:play_pause", "chunk-1"), executionOrder)
    }
}
