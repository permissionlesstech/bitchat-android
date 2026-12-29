package com.bitchat.android.model

import com.bitchat.android.mesh.MeshBridgeTraffic
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NostrCarrierPacketTest {

    @After
    fun tearDown() {
        MeshBridgeTraffic.handler = null
    }

    @Test
    fun encodeMatchesIosGoldenBytesForAllDirections() {
        val geohash = "u4pruy"
        val json = """{"id":"ab","kind":20000}""".toByteArray(Charsets.UTF_8)

        val cases = listOf(
            NostrCarrierPacket.Direction.TO_GATEWAY to 0x01,
            NostrCarrierPacket.Direction.FROM_GATEWAY to 0x02,
            NostrCarrierPacket.Direction.TO_BRIDGE to 0x03,
            NostrCarrierPacket.Direction.FROM_BRIDGE to 0x04
        )

        for ((direction, dirByte) in cases) {
            val packet = requireNotNull(NostrCarrierPacket.create(direction, geohash, json))
            val encoded = packet.encode()

            // iOS TLV-16 layout:
            // 0x01 00 01 <dir>
            // 0x02 00 06 "u4pruy"
            // 0x03 00 18 <json>
            val expected = byteArrayOf(
                0x01, 0x00, 0x01, dirByte.toByte(),
                0x02, 0x00, 0x06
            ) + geohash.toByteArray(Charsets.UTF_8) + byteArrayOf(
                0x03, 0x00, json.size.toByte()
            ) + json

            assertArrayEquals("Golden bytes mismatch for $direction", expected, encoded)
            assertEquals(packet, NostrCarrierPacket.decode(encoded))
        }
    }

    @Test
    fun decodeSkipsUnknownTlvForForwardCompatibility() {
        val base = requireNotNull(
            NostrCarrierPacket.create(
                NostrCarrierPacket.Direction.FROM_BRIDGE,
                "u4pruy",
                """{"kind":20000}""".toByteArray(Charsets.UTF_8)
            )
        )
        val unknownTlv = byteArrayOf(0x7F, 0x00, 0x03, 0x01, 0x02, 0x03)
        val decoded = NostrCarrierPacket.decode(base.encode() + unknownTlv)
        assertEquals(base, decoded)
    }

    @Test
    fun decodeRejectsMalformedDuplicateTruncatedAndUnknownDirections() {
        val valid = requireNotNull(
            NostrCarrierPacket.create(
                NostrCarrierPacket.Direction.TO_GATEWAY,
                "u4pruy",
                """{"kind":20000}""".toByteArray(Charsets.UTF_8)
            )
        ).encode()

        // Truncated
        assertNull(NostrCarrierPacket.decode(valid.copyOf(valid.size - 1)))
        // Trailing garbage byte
        assertNull(NostrCarrierPacket.decode(valid + byteArrayOf(0x00)))
        // Unknown direction 0x05
        val badDir = valid.copyOf().also { it[3] = 0x05 }
        assertNull(NostrCarrierPacket.decode(badDir))
        // Duplicate direction TLV
        assertNull(NostrCarrierPacket.decode(valid + byteArrayOf(0x01, 0x00, 0x01, 0x01)))
        // Empty geohash
        assertNull(NostrCarrierPacket.create(NostrCarrierPacket.Direction.TO_GATEWAY, "", byteArrayOf(1)))
        // Overlong geohash (>12)
        assertNull(
            NostrCarrierPacket.create(
                NostrCarrierPacket.Direction.TO_GATEWAY,
                "u4pruydqqvj12",
                byteArrayOf(1)
            )
        )
        // Oversized event JSON (>16 KiB)
        assertNull(
            NostrCarrierPacket.create(
                NostrCarrierPacket.Direction.TO_GATEWAY,
                "u4pruy",
                ByteArray(NostrCarrierPacket.MAX_EVENT_JSON_BYTES + 1) { 0x41 }
            )
        )
        // Invalid UTF-8 in geohash TLV
        val badUtf8 = byteArrayOf(
            0x01, 0x00, 0x01, 0x01,
            0x02, 0x00, 0x02, 0xFF.toByte(), 0xFE.toByte(),
            0x03, 0x00, 0x02, 0x7B, 0x7D
        )
        assertNull(NostrCarrierPacket.decode(badUtf8))
    }

    @Test
    fun identityAnnouncementRoundTripsBridgeGeohashTlv06() {
        val noiseKey = ByteArray(32) { it.toByte() }
        val signingKey = ByteArray(32) { (it + 64).toByte() }
        val caps = PeerCapabilities(
            PeerCapabilities.LOCAL_SUPPORTED.rawValue or
                PeerCapabilities.GATEWAY.rawValue or
                PeerCapabilities.BRIDGE.rawValue
        )
        val announcement = IdentityAnnouncement.forLocalPeer(
            nickname = "alice",
            noisePublicKey = noiseKey,
            signingPublicKey = signingKey,
            capabilities = caps,
            bridgeGeohash = "u4pruy"
        )
        val encoded = requireNotNull(announcement.encode())
        // TLV 0x06 must be present with length 6 and UTF-8 bytes "u4pruy".
        val expectedTlv = byteArrayOf(0x06, 0x06) + "u4pruy".toByteArray(Charsets.UTF_8)
        assertTrue(
            encoded.toList().windowed(expectedTlv.size).any { it == expectedTlv.toList() }
        )

        val decoded = IdentityAnnouncement.decode(encoded)
        assertNotNull(decoded)
        assertEquals(announcement, decoded)
        assertEquals("u4pruy", decoded?.bridgeGeohash)
        assertTrue(decoded?.capabilities?.contains(PeerCapabilities.GATEWAY) == true)
        assertTrue(decoded?.capabilities?.contains(PeerCapabilities.BRIDGE) == true)
    }

    @Test
    fun nullBridgeHandlerKeepsStaticCapabilitiesForWear() {
        MeshBridgeTraffic.handler = null
        val effective = MeshBridgeTraffic.effectiveCapabilities(PeerCapabilities.LOCAL_SUPPORTED)
        assertEquals(PeerCapabilities.LOCAL_SUPPORTED, effective)
        assertTrue(!effective.contains(PeerCapabilities.GATEWAY))
        assertTrue(!effective.contains(PeerCapabilities.BRIDGE))
    }

    @Test
    fun hasValidGeohashEnforcesCanonicalBase32AndBridgePrecision6() {
        val json = """{"id":"ab"}""".toByteArray(Charsets.UTF_8)
        assertTrue(
            requireNotNull(NostrCarrierPacket.create(NostrCarrierPacket.Direction.FROM_GATEWAY, "u4pruyd", json))
                .hasValidGeohash()
        )
        assertTrue(
            requireNotNull(NostrCarrierPacket.create(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", json))
                .hasValidGeohash()
        )
        assertFalse(
            requireNotNull(NostrCarrierPacket.create(NostrCarrierPacket.Direction.FROM_GATEWAY, "U4PRUY", json))
                .hasValidGeohash()
        )
        assertFalse(
            requireNotNull(NostrCarrierPacket.create(NostrCarrierPacket.Direction.FROM_GATEWAY, "u4pr!y", json))
                .hasValidGeohash()
        )
        assertFalse(
            requireNotNull(NostrCarrierPacket.create(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pru", json))
                .hasValidGeohash()
        )
        assertFalse(
            requireNotNull(NostrCarrierPacket.create(NostrCarrierPacket.Direction.TO_BRIDGE, "u4pruyd", json))
                .hasValidGeohash()
        )
    }
}
