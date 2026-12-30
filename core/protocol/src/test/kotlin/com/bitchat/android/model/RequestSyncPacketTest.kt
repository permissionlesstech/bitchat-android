package com.bitchat.android.model

import com.bitchat.android.protocol.sync.GCSFilter
import com.bitchat.android.protocol.sync.SyncTypeFlags
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RequestSyncPacketTest {

    @Test
    fun `wire-exact encoding includes TLV 0x04 types and TLV 0x05 sinceTimestamp`() {
        val types = SyncTypeFlags.PUBLIC_MESSAGES.union(SyncTypeFlags.GROUP_MESSAGE)
        val since = 0x0102030405060708UL
        val packet = RequestSyncPacket(
            p = 8,
            m = 0x00001234L,
            data = byteArrayOf(0xAA.toByte(), 0xBB.toByte()),
            types = types,
            sinceTimestamp = since
        )

        val encoded = packet.encode()
        val expected = hex(
            "01000108" +                   // 0x01 P = 8
                "02000400001234" +         // 0x02 M = 0x1234
                "030002aabb" +             // 0x03 data = aabb
                "0400020304" +             // 0x04 types = LE(0x0403) -> 0x03, 0x04
                "0500080102030405060708"   // 0x05 sinceTimestamp = BE uint64
        )
        assertArrayEquals(expected, encoded)

        val decoded = RequestSyncPacket.decode(encoded)
        assertEquals(packet, decoded)
        assertEquals(since, decoded?.sinceTimestamp)
        assertEquals(types, decoded?.types)
    }

    @Test
    fun `decode enforces p within 1 to MAX_P`() {
        fun wireWithP(pByte: Int): ByteArray = hex(
            "010001" + String.format("%02x", pByte) +
                "02000400000010" +
                "030001aa"
        )

        assertNull(RequestSyncPacket.decode(wireWithP(0)))
        assertNotNull(RequestSyncPacket.decode(wireWithP(1)))
        assertNotNull(RequestSyncPacket.decode(wireWithP(GCSFilter.MAX_P)))
        assertNull(RequestSyncPacket.decode(wireWithP(GCSFilter.MAX_P + 1)))
        assertNull(RequestSyncPacket.decode(wireWithP(255)))
    }

    @Test
    fun `decode safely skips unknown TLV 0x06 fragmentIdFilter`() {
        val base = RequestSyncPacket(
            p = 7,
            m = 256L,
            data = byteArrayOf(0x11, 0x22, 0x33),
            types = SyncTypeFlags.FRAGMENTS_AND_FILES,
            sinceTimestamp = 1_700_000_000_000UL
        )
        val unknownTlv06 = hex("060004deadbeef")
        val decoded = RequestSyncPacket.decode(base.encode() + unknownTlv06)
        assertEquals(base, decoded)
    }

    @Test
    fun `equals and hashCode compare ByteArray data by value`() {
        val a = RequestSyncPacket(
            p = 7,
            m = 128L,
            data = byteArrayOf(1, 2, 3),
            types = SyncTypeFlags.PUBLIC_MESSAGES,
            sinceTimestamp = 42UL
        )
        val b = RequestSyncPacket(
            p = 7,
            m = 128L,
            data = byteArrayOf(1, 2, 3),
            types = SyncTypeFlags.PUBLIC_MESSAGES,
            sinceTimestamp = 42UL
        )
        val c = RequestSyncPacket(
            p = 7,
            m = 128L,
            data = byteArrayOf(1, 2, 4),
            types = SyncTypeFlags.PUBLIC_MESSAGES,
            sinceTimestamp = 42UL
        )

        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
    }

    private fun hex(input: String): ByteArray =
        input.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
