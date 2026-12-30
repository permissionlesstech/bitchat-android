package com.bitchat.android.protocol

import com.bitchat.android.util.AppConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Per-type payload caps at decode: a payload may reach its type's cap and no
 * further, whether it inflates from a few bytes on the wire or arrives
 * uncompressed (as a reassembled fragment stream does).
 */
class PacketPayloadLimitsTest {

    private val senderID = ByteArray(8) { (it + 1).toByte() }
    private val fixedTimestamp = 1709600000000uL

    private val cappedTypes: List<UByte> = listOf(
        MessageType.MESSAGE.value,
        MessageType.FRAGMENT.value,
        MessageType.ANNOUNCE.value,
        MessageType.LEAVE.value,
        MessageType.NOISE_HANDSHAKE.value,
        MessageType.REQUEST_SYNC.value,
        MessageType.VOICE_FRAME.value,
        MessageType.VIDEO_FRAME.value,
        0x04u, // courier envelope (iOS only)
        MessageType.BOARD_POST.value,
        MessageType.CREW_BEACON.value,
        0x25u, // group message (iOS only)
        0x28u, // Nostr carrier (iOS only)
        0x7Fu // unassigned: future types keep a v1 frame's worth
    )

    @Test
    fun `caps match the iOS table`() {
        assertEquals(128 * 1024, PacketPayloadLimits.maxPayloadBytes(MessageType.MESSAGE.value))
        assertEquals(1_280, PacketPayloadLimits.maxPayloadBytes(MessageType.FRAGMENT.value))
        assertEquals(4 * 1024, PacketPayloadLimits.maxPayloadBytes(MessageType.ANNOUNCE.value))
        assertEquals(8 * 1024, PacketPayloadLimits.maxPayloadBytes(MessageType.REQUEST_SYNC.value))
        assertEquals(64 * 1024, PacketPayloadLimits.maxPayloadBytes(0x04u))
        assertEquals(64 * 1024, PacketPayloadLimits.maxPayloadBytes(0x28u))
        assertEquals(4 * 1024, PacketPayloadLimits.maxPayloadBytes(0x26u))
        assertEquals(4 * 1024, PacketPayloadLimits.maxPayloadBytes(MessageType.CREW_BEACON.value))
        assertEquals(128 * 1024, PacketPayloadLimits.maxPayloadBytes(0x7Fu))
        assertEquals(32, PacketPayloadLimits.maxDeflateRatio(MessageType.FILE_TRANSFER.value))
        assertEquals(32, PacketPayloadLimits.maxDeflateRatio(MessageType.NOISE_ENCRYPTED.value))
        assertEquals(1032, PacketPayloadLimits.maxDeflateRatio(MessageType.MESSAGE.value))
        assertEquals(1032, PacketPayloadLimits.maxDeflateRatio(0x7Fu))
        // Per-type fragment frame limits match iOS PacketPayloadLimits.maxFrameBytes(forType:)
        assertEquals(1_179_760, PacketPayloadLimits.MAX_FRAMED_FILE_BYTES)
        assertEquals(2_396, PacketPayloadLimits.MAX_FRAME_OVERHEAD_BYTES)
        assertEquals(1_182_156, PacketPayloadLimits.maxFrameBytes(MessageType.FILE_TRANSFER.value))
        assertEquals(1_182_156, PacketPayloadLimits.maxFrameBytes(MessageType.NOISE_ENCRYPTED.value))
        assertEquals(AppConstants.Fragmentation.MAX_FRAGMENT_TOTAL_BYTES, PacketPayloadLimits.maxFrameBytes(MessageType.FILE_TRANSFER.value))
        assertEquals(128 * 1024 + 2_396, PacketPayloadLimits.maxFrameBytes(MessageType.MESSAGE.value))
        assertEquals(128 * 1024 + 2_396, PacketPayloadLimits.maxFrameBytes(MessageType.GROUP_MESSAGE.value))
        assertEquals(64 * 1024 + 2_396, PacketPayloadLimits.maxFrameBytes(0x04u))
        assertEquals(64 * 1024 + 2_396, PacketPayloadLimits.maxFrameBytes(0x28u))
        assertEquals(8 * 1024 + 2_396, PacketPayloadLimits.maxFrameBytes(MessageType.REQUEST_SYNC.value))
        assertEquals(4 * 1024 + 2_396, PacketPayloadLimits.maxFrameBytes(MessageType.ANNOUNCE.value))
        assertEquals(128 * 1024 + 2_396, PacketPayloadLimits.maxFrameBytes(0x7Fu))
    }

    @Test
    fun `media types keep the framed-file ceiling`() {
        val max = AppConstants.Protocol.MAX_PAYLOAD_LENGTH
        assertEquals(max, PacketPayloadLimits.maxPayloadBytes(MessageType.FILE_TRANSFER.value))
        assertEquals(max, PacketPayloadLimits.maxPayloadBytes(MessageType.NOISE_ENCRYPTED.value))
    }

    @Test
    fun `compressed payload inflates to its type cap and no further`() {
        for (type in cappedTypes) {
            val cap = PacketPayloadLimits.maxPayloadBytes(type)
            assertTrue(cap < AppConstants.Protocol.MAX_PAYLOAD_LENGTH)

            assertEquals(
                "type $type at cap",
                cap,
                decodeCompressed(type, originalSize = cap)?.payload?.size
            )
            var calls = 0
            val pastCap = BinaryProtocol.decodeForTesting(compressedFrame(type, cap + 1)) { _, size ->
                calls += 1
                ByteArray(size)
            }
            assertNull("type $type past cap", pastCap)
            assertEquals("type $type past cap must not reach the decompressor", 0, calls)
        }
    }

    @Test
    fun `compressed wire payload reaches its type cap and no further`() {
        for (type in cappedTypes) {
            val cap = PacketPayloadLimits.maxPayloadBytes(type)

            val atCap = decodeCompressed(type, originalSize = 1, compressedSize = cap)
            assertNotNull("type $type compressed wire at cap", atCap)
            assertEquals(1, atCap!!.payload.size)
            assertEquals(1 + cap, atCap.retainedPayloadBytes)

            var calls = 0
            val pastCap = BinaryProtocol.decodeForTesting(
                compressedFrame(type, originalSize = 1, compressedSize = cap + 1)
            ) { _, size ->
                calls += 1
                ByteArray(size)
            }
            assertNull("type $type compressed wire past cap", pastCap)
            assertEquals("type $type compressed wire past cap must not reach the decompressor", 0, calls)
        }
    }

    @Test
    fun `uncompressed payload reaches its type cap and no further`() {
        for (type in cappedTypes) {
            val cap = PacketPayloadLimits.maxPayloadBytes(type)

            val atCap = BinaryProtocol.decode(uncompressedFrame(type, cap))
            assertNotNull("type $type at cap", atCap)
            assertEquals(cap, atCap!!.payload.size)

            assertNull("type $type past cap", BinaryProtocol.decode(uncompressedFrame(type, cap + 1)))
        }
    }

    @Test
    fun `media payload above every control cap still decodes`() {
        val size = 256 * 1024
        for (type in listOf(MessageType.FILE_TRANSFER.value, MessageType.NOISE_ENCRYPTED.value)) {
            assertEquals(size, BinaryProtocol.decode(uncompressedFrame(type, size))?.payload?.size)
            assertEquals(size, decodeCompressed(type, originalSize = size)?.payload?.size)
        }
    }

    @Test
    fun `media declared expansion beyond 32 to 1 never reaches the decompressor`() {
        val compressedSize = 16
        for (type in listOf(MessageType.FILE_TRANSFER.value, MessageType.NOISE_ENCRYPTED.value)) {
            val atBound = compressedSize * PacketPayloadLimits.MAX_MEDIA_DEFLATE_RATIO

            assertEquals(
                "type $type at 32x",
                atBound,
                decodeCompressed(type, originalSize = atBound, compressedSize = compressedSize)?.payload?.size
            )

            var calls = 0
            val pastBound = BinaryProtocol.decodeForTesting(
                compressedFrame(type, atBound + 1, compressedSize)
            ) { _, size ->
                calls += 1
                ByteArray(size)
            }
            assertNull("type $type past 32x", pastBound)
            assertEquals("type $type past 32x must not reach the decompressor", 0, calls)
        }
    }

    @Test
    fun `non-media declared expansion beyond the DEFLATE bound never reaches the decompressor`() {
        val compressedSize = 16
        val type = MessageType.MESSAGE.value
        val atBound = compressedSize * PacketPayloadLimits.MAX_DEFLATE_RATIO

        assertEquals(
            atBound,
            decodeCompressed(type, originalSize = atBound, compressedSize = compressedSize)?.payload?.size
        )

        var calls = 0
        val pastBound = BinaryProtocol.decodeForTesting(
            compressedFrame(type, atBound + 1, compressedSize)
        ) { _, size ->
            calls += 1
            ByteArray(size)
        }
        assertNull(pastBound)
        assertEquals(0, calls)
    }

    private fun decodeCompressed(
        type: UByte,
        originalSize: Int,
        compressedSize: Int = minimumCompressedSize(type, originalSize)
    ): BitchatPacket? =
        BinaryProtocol.decodeForTesting(compressedFrame(type, originalSize, compressedSize)) { _, size ->
            ByteArray(size)
        }

    private fun minimumCompressedSize(type: UByte, originalSize: Int): Int {
        val ratio = PacketPayloadLimits.maxDeflateRatio(type)
        return (originalSize + ratio - 1) / ratio
    }

    private fun compressedFrame(
        type: UByte,
        originalSize: Int,
        compressedSize: Int = minimumCompressedSize(type, originalSize)
    ): ByteArray {
        val payloadLength = 4 + compressedSize
        return ByteBuffer.allocate(16 + 8 + payloadLength).apply {
            order(ByteOrder.BIG_ENDIAN)
            put(2.toByte())
            put(type.toByte())
            put(5.toByte())
            putLong(fixedTimestamp.toLong())
            put(BinaryProtocol.Flags.IS_COMPRESSED.toByte())
            putInt(payloadLength)
            put(senderID)
            putInt(originalSize)
            put(ByteArray(compressedSize) { 0x55 })
        }.array()
    }

    private fun uncompressedFrame(type: UByte, payloadSize: Int): ByteArray =
        ByteBuffer.allocate(16 + 8 + payloadSize).apply {
            order(ByteOrder.BIG_ENDIAN)
            put(2.toByte())
            put(type.toByte())
            put(5.toByte())
            putLong(fixedTimestamp.toLong())
            put(0.toByte())
            putInt(payloadSize)
            put(senderID)
            put(ByteArray(payloadSize) { 0x2A })
        }.array()
}
