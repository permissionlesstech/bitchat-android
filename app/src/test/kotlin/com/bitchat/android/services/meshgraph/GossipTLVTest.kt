package com.bitchat.android.services.meshgraph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GossipTLVTest {
    @Test
    fun encodeAndDecodeRoundTrip() {
        val ids = listOf(
            "0123456789abcdef",
            "AABBCCDDEEFF0011",
            "0011223344556677"
        )
        val tlv = GossipTLV.encodeNeighbors(ids)
        val decoded = GossipTLV.decodeNeighborsFromAnnouncementPayload(tlv)
        assertEquals(
            listOf("0123456789abcdef", "aabbccddeeff0011", "0011223344556677"),
            decoded
        )
    }

    @Test
    fun missingNeighborTlvReturnsNull() {
        assertNull(GossipTLV.decodeNeighborsFromAnnouncementPayload(byteArrayOf(0x01, 0x01, 0x00)))
    }
}
