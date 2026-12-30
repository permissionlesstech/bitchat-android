package com.bitchat.android.contracts

import com.bitchat.android.protocol.BinaryProtocol
import com.bitchat.android.protocol.CompressionUtil
import com.bitchat.android.protocol.MessageType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Golden vectors for the per-type payload admission rules in
 * docs/PACKET_PAYLOAD_LIMITS.md.
 *
 * Every frame is literal wire bytes with a real raw-DEFLATE body (zlib level 9,
 * window bits -15), decoded through the production decompressor. Sender
 * 1011121314151617, timestamp 0x0102030405060708, TTL 7, flags IS_COMPRESSED,
 * no padding.
 */
class PacketPayloadLimitsWireContractTest {

    @Test
    fun `v1 announce inflating to exactly 4 KiB is accepted`() {
        val packet = BinaryProtocol.decode(hex(ANNOUNCE_4096))

        assertNotNull(packet)
        assertEquals(MessageType.ANNOUNCE.value, packet!!.type)
        assertArrayEquals(ByteArray(4096), packet.payload)
    }

    @Test
    fun `v1 announce inflating one byte past 4 KiB is rejected`() {
        assertNull(BinaryProtocol.decode(hex(ANNOUNCE_4097)))
    }

    @Test
    fun `v2 public message inflating to exactly 128 KiB is accepted`() {
        // 143 deflate bytes for 131,072 bytes (~917:1): a dense real stream stays
        // inside DEFLATE's 1032:1 bound.
        val packet = BinaryProtocol.decode(hex(MESSAGE_131072))

        assertNotNull(packet)
        assertEquals(MessageType.MESSAGE.value, packet!!.type)
        assertArrayEquals(ByteArray(131_072), packet.payload)
    }

    @Test
    fun `v2 public message inflating one byte past 128 KiB is rejected`() {
        assertNull(BinaryProtocol.decode(hex(MESSAGE_131073)))
    }

    @Test
    fun `file transfer inside the 32 to 1 media bound is accepted`() {
        val packet = BinaryProtocol.decode(hex(FILE_TRANSFER_4096_RATIO_25))

        assertNotNull(packet)
        assertEquals(MessageType.FILE_TRANSFER.value, packet!!.type)
        assertArrayEquals(ByteArray(4096) { (it % 128).toByte() }, packet.payload)
    }

    @Test
    fun `file transfer past the 32 to 1 media bound is rejected before inflating`() {
        // Byte-identical to MESSAGE_131073 except the type byte (0x22): 131,073
        // bytes from 143 deflate bytes, past the media cap but below raw DEFLATE's
        // hard ceiling. The media rule must reject it before allocation.
        var calls = 0
        val packet = BinaryProtocol.decodeForTesting(hex(FILE_TRANSFER_131073)) { data, size ->
            calls += 1
            CompressionUtil.decompress(data, size)
        }

        assertNull(packet)
        assertEquals(0, calls)
    }

    @Test
    fun `non-media declaration beyond 1032 to 1 is rejected before inflating`() {
        // Two deflate bytes (an empty final fixed-Huffman block) declaring 2,065 bytes:
        // one past 2 x 1032. No stream can produce that, so the decoder must not try.
        var calls = 0
        val packet = BinaryProtocol.decodeForTesting(hex(MESSAGE_RATIO_2065)) { data, size ->
            calls += 1
            CompressionUtil.decompress(data, size)
        }

        assertNull(packet)
        assertEquals(0, calls)
    }

    @Test
    fun `v2 announce with compressed wire payload at 4 KiB is accepted`() {
        val packet = BinaryProtocol.decode(hex(ANNOUNCE_WIRE_4096))

        assertNotNull(packet)
        assertEquals(MessageType.ANNOUNCE.value, packet!!.type)
        assertArrayEquals(byteArrayOf(0x41), packet.payload)
        assertEquals(4097, packet.retainedPayloadBytes)
    }

    @Test
    fun `v2 announce with compressed wire payload one byte past 4 KiB is rejected before inflating`() {
        var calls = 0
        val packet = BinaryProtocol.decodeForTesting(hex(ANNOUNCE_WIRE_4097)) { data, size ->
            calls += 1
            CompressionUtil.decompress(data, size)
        }

        assertNull(packet)
        assertEquals(0, calls)
    }

    private fun hex(value: String): ByteArray =
        value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private companion object {
        const val ANNOUNCE_4096 =
            "0101070102030405060708040016101112131415161710" +
                "00edc1010d000000c2a0f74f6d0f0714000000f06e"
        const val ANNOUNCE_4097 =
            "0101070102030405060708040016101112131415161710" +
                "01edc1010d000000c2a0f74f6d0f0714000000706f"

        // 818 empty raw-DEFLATE stored blocks (5 B each = 4,090 B) plus a final stored block
        // of 1 byte (6 B -> 4,096 B) or 2 bytes (7 B -> 4,097 B).
        val ANNOUNCE_WIRE_4096 =
            "020107010203040506070804000010041011121314151617" +
                "00000001" +
                "000000ffff".repeat(818) +
                "010100feff41"
        val ANNOUNCE_WIRE_4097 =
            "020107010203040506070804000010051011121314151617" +
                "00000002" +
                "000000ffff".repeat(818) +
                "010200fdff4142"

        // Header, sender, 4-byte original size, then the 143-byte deflate body.
        val MESSAGE_131072 =
            "020207010203040506070804000000931011121314151617" +
                "00020000" +
                "edc13101000000c2a0f54fed610da0" + "00".repeat(127) + "6e"
        val MESSAGE_131073 =
            "020207010203040506070804000000931011121314151617" +
                "00020001" +
                "edc13101000000c2a0f54fed630ca0" + "00".repeat(127) + "6e"
        val FILE_TRANSFER_131073 =
            "022207010203040506070804000000931011121314151617" +
                "00020001" +
                "edc13101000000c2a0f54fed630ca0" + "00".repeat(127) + "6e"

        val FILE_TRANSFER_4096_RATIO_25 =
            "022207010203040506070804000000ab1011121314151617" +
                "000010006360646266616563e7e0e4e2e6e1e5e3171014121611151397909492969195935750545256515553" +
                "d7d0d4d2d6d1d5d33730343236313533b7b0b4b2b6b1b5b37770747276717573f7f0f4f2f6f1f5f30f080c0a" +
                "0e090d0b8f888c8a8e898d8b4f484c4a4e494d4bcfc8cccacec9cdcb2f282c2a2e292d2bafa8acaaaea9adab" +
                "6718b57fd4fe51fb47ed1fb57fd4fe51fb47ed1fb57fd4fe51fb47ed1fb57fd4fe51fb696e3f00"

        const val MESSAGE_RATIO_2065 =
            "020207010203040506070804000000061011121314151617" +
                "00000811" +
                "0300"
    }
}
