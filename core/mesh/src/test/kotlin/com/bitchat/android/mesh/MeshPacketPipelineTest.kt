package com.bitchat.android.mesh

import com.bitchat.android.protocol.BinaryProtocol
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.CompressionUtil
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.services.meshgraph.MeshGraphService
import com.bitchat.android.services.meshgraph.RoutePlanner
import com.bitchat.android.sync.GCSFilter
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexNibbleOrNegative
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshPacketPipelineTest {

    @Test
    fun `hex encoding and decoding preserve round-trip and caller invalid-input rules`() {
        val bytes = ByteArray(256) { it.toByte() }
        val hex = bytes.toHexString()
        assertEquals(512, hex.length)
        assertEquals("00010203", bytes.toHexString(4))
        assertArrayEquals(bytes, hex.dataFromHexString())
        assertArrayEquals(bytes, "  0x${hex.uppercase()}  ".dataFromHexString())
        assertArrayEquals(byteArrayOf(0x01, 0x02), "\u20030102\u2003".dataFromHexString())
        assertNull("\u00000102".dataFromHexString())
        assertNull("0102\u0000".dataFromHexString())
        assertNull("abc".dataFromHexString())
        assertNull("zz".dataFromHexString())
        assertEquals(-1, hexNibbleOrNegative('z'))
        assertEquals(15, hexNibbleOrNegative('F'))
        assertArrayEquals(
            byteArrayOf(0x01, 0x23, 0x45, 0x67, 0x89.toByte(), 0xab.toByte(), 0xcd.toByte(), 0xef.toByte()),
            MeshPacketUtils.hexStringToByteArray("0123456789abcdef")
        )
    }

    @Test
    fun `compression entropy check matches threshold behavior`() {
        // Too small
        assertFalse(CompressionUtil.shouldCompress(ByteArray(50) { 0x41 }))
        // Highly repetitive -> should compress
        assertTrue(CompressionUtil.shouldCompress(ByteArray(500) { (it % 10).toByte() }))
        // All 256 unique bytes -> high entropy -> should not compress
        assertFalse(CompressionUtil.shouldCompress(ByteArray(512) { (it and 0xFF).toByte() }))
        // Exactly 90% unique out of 200 -> 180 unique -> 0.9 -> false
        val exactly90 = ByteArray(200) { idx -> if (idx < 180) idx.toByte() else 0 }
        assertFalse(CompressionUtil.shouldCompress(exactly90))
        // 179 unique out of 200 -> 0.895 < 0.9 -> true
        val below90 = ByteArray(200) { idx -> if (idx < 179) idx.toByte() else 0 }
        assertTrue(CompressionUtil.shouldCompress(below90))
    }

    @Test
    fun `BinaryProtocol encode round-trips v1 and v2 routed packets`() {
        val sender = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val recipient = byteArrayOf(9, 10, 11, 12, 13, 14, 15, 16)
        val hop = byteArrayOf(21, 22, 23, 24, 25, 26, 27, 28)
        val sig = ByteArray(64) { (it * 3).toByte() }
        val payload = "hello mesh optimization test ".repeat(10).toByteArray()

        val v1 = BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = sender,
            recipientID = recipient,
            timestamp = 1_700_000_000_000uL,
            payload = payload,
            signature = sig,
            ttl = 7u
        )
        assertEquals(v1, BinaryProtocol.decode(BinaryProtocol.encode(v1, padding = true)!!))
        assertEquals(v1, BinaryProtocol.decode(BinaryProtocol.encode(v1, padding = false)!!))

        val v2 = BitchatPacket(
            version = 2u,
            type = MessageType.MESSAGE.value,
            senderID = sender,
            recipientID = recipient,
            timestamp = 1_700_000_000_000uL,
            payload = payload,
            signature = sig,
            ttl = 7u,
            route = listOf(hop)
        )
        val encodedPadded = BinaryProtocol.encode(v2, padding = true)
        assertNotNull(encodedPadded)
        val decoded = BinaryProtocol.decode(encodedPadded!!)
        assertNotNull(decoded)
        assertEquals(v2, decoded)

        val encodedUnpadded = BinaryProtocol.encode(v2, padding = false)
        assertNotNull(encodedUnpadded)
        assertEquals(v2, BinaryProtocol.decode(encodedUnpadded!!))
    }

    @Test
    fun `BinaryProtocol padded v2 encode matches literal golden wire vector`() {
        val packet = BitchatPacket(
            version = 2u,
            type = MessageType.MESSAGE.value, // 0x02
            senderID = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08),
            recipientID = null,
            timestamp = 0x0000018B_00000001uL,
            payload = byteArrayOf(0x41, 0x42, 0x43, 0x44), // "ABCD"
            signature = null,
            ttl = 5u
        )

        val encoded = BinaryProtocol.encode(packet, padding = true)
        assertNotNull(encoded)
        // Raw v2 size = 16 (header) + 8 (senderID) + 4 (payload) = 28 bytes.
        // MessagePadding.optimalBlockSize(28) pads to 256 bytes with 228 bytes of 0xE4 (PKCS#7).
        assertEquals(256, encoded!!.size)
        val expectedHeaderAndBody = byteArrayOf(
            // version=2, type=0x02, ttl=5
            0x02, 0x02, 0x05,
            // timestamp big-endian 0x0000018B00000001
            0x00, 0x00, 0x01, 0x8B.toByte(), 0x00, 0x00, 0x00, 0x01,
            // flags=0x00 (no recipient, no signature, uncompressed, no route)
            0x00,
            // v2 4-byte payload length = 4
            0x00, 0x00, 0x00, 0x04,
            // senderID
            0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08,
            // payload "ABCD"
            0x41, 0x42, 0x43, 0x44
        )
        val expectedFull = ByteArray(256) { idx ->
            if (idx < expectedHeaderAndBody.size) expectedHeaderAndBody[idx] else 228.toByte()
        }
        assertArrayEquals(expectedFull, encoded)
        assertEquals(packet, BinaryProtocol.decode(encoded))
    }

    @Test
    fun `source-routed v2 golden wire vector pins TTL-bounded acceptance and rejection`() {
        val senderHex = "0102030405060708"
        val hop1Hex = "1112131415161718"
        val hop2Hex = "2122232425262728"
        val recipientHex = "090a0b0c0d0e0f10"
        val timestamp = 0x0000018B_00000001uL
        val payload = byteArrayOf(0x41, 0x42, 0x43, 0x44) // "ABCD"

        MeshGraphService.resetForTesting()
        try {
            val graph = MeshGraphService.getInstance()
            graph.updateFromAnnouncement(senderHex, "S", listOf(hop1Hex), 100uL)
            graph.updateFromAnnouncement(hop1Hex, "H1", listOf(senderHex, hop2Hex), 100uL)
            graph.updateFromAnnouncement(hop2Hex, "H2", listOf(hop1Hex, recipientHex), 100uL)
            graph.updateFromAnnouncement(recipientHex, "R", listOf(hop2Hex), 100uL)

            // Acceptance when route.size <= ttl (2 intermediate relays with TTL = 2)
            val acceptedPath = RoutePlanner.shortestPath(senderHex, recipientHex, maxRelays = 2)
            assertEquals(listOf(senderHex, hop1Hex, hop2Hex, recipientHex), acceptedPath)
            val acceptedPacket = BitchatPacket(
                version = 2u,
                type = MessageType.MESSAGE.value, // 0x02
                senderID = MeshPacketUtils.hexStringToByteArray(senderHex),
                recipientID = MeshPacketUtils.hexStringToByteArray(recipientHex),
                timestamp = timestamp,
                payload = payload,
                signature = null,
                ttl = 2u,
                route = acceptedPath!!.subList(1, acceptedPath.size - 1)
                    .map(MeshPacketUtils::hexStringToByteArray)
            )
            val expectedRoutedWire = byteArrayOf(
                // version=2, type=0x02, ttl=2
                0x02, 0x02, 0x02,
                // timestamp big-endian 0x0000018B00000001
                0x00, 0x00, 0x01, 0x8B.toByte(), 0x00, 0x00, 0x00, 0x01,
                // flags=0x09 (HAS_RECIPIENT | HAS_ROUTE)
                0x09,
                // v2 4-byte payload length = 4
                0x00, 0x00, 0x00, 0x04,
                // senderID
                0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08,
                // recipientID
                0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10,
                // route count = 2, followed by 2 intermediate 8-byte hop IDs
                0x02,
                0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18,
                0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28,
                // payload "ABCD"
                0x41, 0x42, 0x43, 0x44
            )
            val encodedRouted = BinaryProtocol.encode(acceptedPacket, padding = false)
            assertNotNull(encodedRouted)
            assertArrayEquals(expectedRoutedWire, encodedRouted)
            assertEquals(acceptedPacket, BinaryProtocol.decode(expectedRoutedWire))

            // In-transit / signing-preimage frames have decremented TTL (route.size > ttl) and must still decode
            val inTransitTtl0Wire = expectedRoutedWire.copyOf().also { it[2] = 0x00 }
            assertEquals(acceptedPacket.copy(ttl = 0u), BinaryProtocol.decode(inTransitTtl0Wire))

            // Rejection when route.size > ttl (2 intermediate relays needed, but TTL = 1)
            assertNull(RoutePlanner.shortestPath(senderHex, recipientHex, maxRelays = 1))
            val unroutedPacket = BitchatPacket(
                version = 1u,
                type = MessageType.MESSAGE.value,
                senderID = MeshPacketUtils.hexStringToByteArray(senderHex),
                recipientID = MeshPacketUtils.hexStringToByteArray(recipientHex),
                timestamp = timestamp,
                payload = payload,
                signature = null,
                ttl = 1u,
                route = null
            )
            val expectedUnroutedWire = byteArrayOf(
                // version=1, type=0x02, ttl=1
                0x01, 0x02, 0x01,
                // timestamp big-endian 0x0000018B00000001
                0x00, 0x00, 0x01, 0x8B.toByte(), 0x00, 0x00, 0x00, 0x01,
                // flags=0x01 (HAS_RECIPIENT only; HAS_ROUTE clear)
                0x01,
                // v1 2-byte payload length = 4
                0x00, 0x04,
                // senderID
                0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08,
                // recipientID
                0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10,
                // payload "ABCD"
                0x41, 0x42, 0x43, 0x44
            )
            val encodedUnrouted = BinaryProtocol.encode(unroutedPacket, padding = false)
            assertNotNull(encodedUnrouted)
            assertArrayEquals(expectedUnroutedWire, encodedUnrouted)
            assertEquals(unroutedPacket, BinaryProtocol.decode(expectedUnroutedWire))
        } finally {
            MeshGraphService.resetForTesting()
        }
    }

    @Test
    fun `PeerManager startup cleanup does not crash under immediately executing dispatcher`() {
        val peerManager = PeerManager(cleanupDispatcher = Dispatchers.Unconfined)
        try {
            assertEquals(0, peerManager.getActivePeerCount())
            peerManager.updatePeerLastSeen("0102030405060708")
        } finally {
            peerManager.shutdown()
        }
    }

    @Test
    fun `FragmentManager reassembly preserves payload bytes`() {
        val manager = FragmentManager()
        try {
            val largePayload = ByteArray(2500) { (it * 31).toByte() }
            val original = BitchatPacket(
                version = 1u,
                type = MessageType.FILE_TRANSFER.value,
                senderID = MeshPacketUtils.hexStringToByteArray("0102030405060708"),
                timestamp = 1_700_000_000_000uL,
                payload = largePayload,
                ttl = 5u
            )
            val fragments = manager.createFragments(original)
            assertTrue("expected multiple fragments", fragments.size > 1)
            var reassembled: BitchatPacket? = null
            for (frag in fragments) {
                reassembled = manager.handleFragment(frag)
            }
            assertNotNull(reassembled)
            assertArrayEquals(largePayload, reassembled!!.payload)
            assertEquals(0u.toUByte(), reassembled.ttl)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `GCSFilter precomputed hashes produce identical membership results`() {
        val ids = List(200) { idx ->
            ByteArray(16) { b -> ((idx * 17 + b) and 0xFF).toByte() }
        }
        val params = GCSFilter.buildFilter(ids, maxBytes = 128, targetFpr = 0.01)
        assertTrue(params.data.size <= 128)
        val sorted = GCSFilter.decodeToSortedSet(params.p, params.m, params.data)
        val encodedCount = (params.m ushr params.p).toInt().coerceAtMost(ids.size)
        for (i in 0 until encodedCount) {
            val v = GCSFilter.h64(ids[i]) % params.m
            val nonZero = if (v == 0L) 1L else v
            assertTrue("encoded id $i must be present", GCSFilter.contains(sorted, nonZero))
        }
    }

    @Test
    fun `MeshGraphService skips snapshot rebuild on unchanged announces and RoutePlanner BFS finds shortest path`() {
        MeshGraphService.resetForTesting()
        val graph = MeshGraphService.getInstance()
        graph.updateFromAnnouncement("a", "Alice", listOf("b"), 100uL)
        graph.updateFromAnnouncement("b", "Bob", listOf("a", "c"), 100uL)
        graph.updateFromAnnouncement("c", "Carol", listOf("b"), 100uL)

        val snapshotBefore = graph.graphState.value
        // Newer timestamp, identical nickname and neighbors -> should keep the exact same snapshot instance
        graph.updateFromAnnouncement("b", "Bob", listOf("a", "c"), 200uL)
        assertTrue(snapshotBefore === graph.graphState.value)

        val path = RoutePlanner.shortestPath("a", "c")
        assertEquals(listOf("a", "b", "c"), path)
        MeshGraphService.resetForTesting()
    }

    @Test
    fun `RoutePlanner enforces maxRelays boundaries and avoids Int overflow`() {
        MeshGraphService.resetForTesting()
        try {
            val chain = (0..9).map { "n$it" }
            val graph = MeshGraphService.getInstance()
            chain.forEachIndexed { idx, id ->
                val neighbors = buildList {
                    if (idx > 0) add(chain[idx - 1])
                    if (idx < chain.lastIndex) add(chain[idx + 1])
                }
                graph.updateFromAnnouncement(id, id, neighbors, 100uL)
            }

            // Default maxRelays is 7 intermediates (8 links, 9 nodes)
            assertEquals(chain.subList(0, 9), RoutePlanner.shortestPath("n0", "n8"))
            assertNull(RoutePlanner.shortestPath("n0", "n9"))
            assertEquals(chain, RoutePlanner.shortestPath("n0", "n9", maxRelays = 8))

            // maxRelays = 0 allows self and direct neighbor only
            assertEquals(listOf("n0"), RoutePlanner.shortestPath("n0", "n0", maxRelays = 0))
            assertEquals(listOf("n0", "n1"), RoutePlanner.shortestPath("n0", "n1", maxRelays = 0))
            assertNull(RoutePlanner.shortestPath("n0", "n2", maxRelays = 0))

            // Negative maxRelays rejects even identical endpoints
            assertNull(RoutePlanner.shortestPath("n0", "n0", maxRelays = -1))
            assertNull(RoutePlanner.shortestPath("n0", "n1", maxRelays = -1))
            assertNull(RoutePlanner.shortestPath("n0", "n0", maxRelays = Int.MIN_VALUE))

            // Int.MAX_VALUE must not overflow when adding 1 link
            assertEquals(chain, RoutePlanner.shortestPath("n0", "n9", maxRelays = Int.MAX_VALUE))
        } finally {
            MeshGraphService.resetForTesting()
        }
    }

    @Test
    fun `RoutePlanner BFS ignores unconfirmed shortcuts handles cycles and stops on disconnected graphs`() {
        MeshGraphService.resetForTesting()
        try {
            val graph = MeshGraphService.getInstance()
            // Unconfirmed shortcut s -> t (t does not announce s), cycles s-x-a-s and a-b-c-a,
            // confirmed shortest path s -> a -> b -> t (2 intermediates), plus disconnected d1-d2.
            graph.updateFromAnnouncement("s", "s", listOf("a", "x", "t"), 100uL)
            graph.updateFromAnnouncement("x", "x", listOf("s", "a"), 100uL)
            graph.updateFromAnnouncement("a", "a", listOf("s", "x", "b", "c"), 100uL)
            graph.updateFromAnnouncement("c", "c", listOf("a", "b"), 100uL)
            graph.updateFromAnnouncement("b", "b", listOf("a", "c", "t"), 100uL)
            graph.updateFromAnnouncement("t", "t", listOf("b"), 100uL)
            graph.updateFromAnnouncement("d1", "d1", listOf("d2"), 100uL)
            graph.updateFromAnnouncement("d2", "d2", listOf("d1"), 100uL)

            assertNull(RoutePlanner.shortestPath("s", "t", maxRelays = 0))
            assertNull(RoutePlanner.shortestPath("s", "t", maxRelays = 1))
            assertEquals(listOf("s", "a", "b", "t"), RoutePlanner.shortestPath("s", "t", maxRelays = 2))
            assertNull(RoutePlanner.shortestPath("s", "d1", maxRelays = 7))
            assertEquals(listOf("d1", "d2"), RoutePlanner.shortestPath("d1", "d2", maxRelays = 0))
        } finally {
            MeshGraphService.resetForTesting()
        }
    }

    @Test
    fun `DebugSettingsManager records atomic totals and rolling 1m and 15m rates while sheet is hidden`() {
        val dbg = DebugSettingsManager.getInstance()
        dbg.setDebugSheetVisible(false)
        val beforeFlowCount = dbg.relayStats.value.totalIncomingCount
        val beforeOutgoingFlowCount = dbg.relayStats.value.totalOutgoingCount
        val pkt = BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = MeshPacketUtils.hexStringToByteArray("1122334455667788"),
            timestamp = 1_700_000_000_000uL,
            payload = byteArrayOf(1, 2, 3),
            ttl = 7u
        )
        repeat(5) {
            dbg.logIncoming(pkt, "1122334455667788", "peer", "AA:BB:CC:DD:EE:FF", "0102030405060708")
        }
        repeat(3) {
            dbg.logOutgoing("MESSAGE", "1122334455667788", "peer", "AA:BB:CC:DD:EE:FF")
        }
        // UI StateFlow was not churned while hidden
        assertEquals(beforeFlowCount, dbg.relayStats.value.totalIncomingCount)
        assertEquals(beforeOutgoingFlowCount, dbg.relayStats.value.totalOutgoingCount)

        // Opening debug sheet snapshots both cumulative totals and rolling 1m/15m rates immediately
        dbg.setDebugSheetVisible(true)
        val opened = dbg.relayStats.value
        assertTrue(opened.totalIncomingCount >= beforeFlowCount + 5)
        assertTrue(opened.lastMinuteIncoming >= 5)
        assertTrue(opened.last15MinuteIncoming >= 5)
        assertTrue(opened.totalOutgoingCount >= beforeOutgoingFlowCount + 3)
        assertTrue(opened.lastMinuteOutgoing >= 3)
        assertTrue(opened.last15MinuteOutgoing >= 3)
        dbg.setDebugSheetVisible(false)
    }
}
