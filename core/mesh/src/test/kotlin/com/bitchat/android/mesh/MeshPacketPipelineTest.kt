package com.bitchat.android.mesh

import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.mesh.graph.MeshGraphService
import com.bitchat.android.mesh.graph.RoutePlanner
import com.bitchat.android.mesh.peer.PeerManager
import com.bitchat.android.protocol.BinaryProtocol
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.CompressionUtil
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.protocol.sync.GCSFilter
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
    fun `source-routed v2 golden wire vector matches applyRoute bounds and decodes with decremented ttl`() {
        val nodes = listOf("0102030405060708", "1112131415161718", "2122232425262728", "090a0b0c0d0e0f10")
        withLinearGraph(nodes) {
            val base = BitchatPacket(
                version = 1u, type = MessageType.MESSAGE.value,
                senderID = MeshPacketUtils.hexStringToByteArray(nodes[0]),
                recipientID = MeshPacketUtils.hexStringToByteArray(nodes[3]),
                timestamp = 0x0000018B_00000001uL, payload = byteArrayOf(0x41, 0x42, 0x43, 0x44), ttl = 2u
            )
            val expectedWire = byteArrayOf(
                0x02, 0x02, 0x02, // version=2, type=0x02, ttl=2
                0x00, 0x00, 0x01, 0x8B.toByte(), 0x00, 0x00, 0x00, 0x01, // timestamp
                0x09, // flags: HAS_RECIPIENT | HAS_ROUTE
                0x00, 0x00, 0x00, 0x04, // v2 4-byte payload length = 4
                0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, // senderID
                0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, // recipientID
                0x02, // route count = 2
                0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18, // hop 1
                0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, // hop 2
                0x41, 0x42, 0x43, 0x44 // payload "ABCD"
            )
            val routed = RoutePlanner.applyRoute(nodes[0], base)
            assertEquals(2u.toUByte(), routed.version)
            assertEquals(2u.toUByte(), routed.ttl)
            assertEquals(nodes.subList(1, 3), routed.route?.map { it.toHexString() })
            val routedWire = BinaryProtocol.encode(routed, padding = false)!!
            assertTrue((routedWire[11].toUByte() and BinaryProtocol.Flags.HAS_ROUTE) != 0u.toUByte())
            assertArrayEquals(expectedWire, routedWire)
            assertEquals(routed, BinaryProtocol.decode(expectedWire))
            assertEquals(routed.copy(ttl = 0u), BinaryProtocol.decode(expectedWire.copyOf().also { it[2] = 0x00 }))

            val unrouted = RoutePlanner.applyRoute(nodes[0], base.copy(ttl = 1u))
            assertEquals(1u.toUByte(), unrouted.version)
            assertEquals(1u.toUByte(), unrouted.ttl)
            assertNull(unrouted.route)
            val unroutedWire = BinaryProtocol.encode(unrouted, padding = false)!!
            assertEquals(0u.toUByte(), unroutedWire[11].toUByte() and BinaryProtocol.Flags.HAS_ROUTE)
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

    private fun withLinearGraph(nodes: List<String>, block: () -> Unit) {
        MeshGraphService.resetForTesting()
        try {
            val graph = MeshGraphService.getInstance()
            nodes.forEachIndexed { idx, id ->
                graph.updateFromAnnouncement(id, id, listOfNotNull(nodes.getOrNull(idx - 1), nodes.getOrNull(idx + 1)), 100uL)
            }
            block()
        } finally {
            MeshGraphService.resetForTesting()
        }
    }

    @Test
    fun `RoutePlanner applyRoute enforces TTL bounds strips stale routes and preserves broadcast`() {
        val chain = (0..9).map { "000000000000000$it" }
        withLinearGraph(chain) {
            val hex = MeshPacketUtils::hexStringToByteArray
            val sync = BitchatPacket(
                version = 1u, type = MessageType.REQUEST_SYNC.value,
                senderID = hex(chain[0]), recipientID = hex(chain[2]),
                timestamp = 1_700_000_000_000uL, payload = byteArrayOf(1, 2, 3), ttl = 0u
            )
            assertEquals(sync, RoutePlanner.applyRoute(chain[0], sync))
            val staleCleared = RoutePlanner.applyRoute(chain[0], sync.copy(version = 2u, route = listOf(hex(chain[1]))))
            assertEquals(sync.copy(version = 2u), staleCleared)
            assertNull(staleCleared.route)

            val oneHop = RoutePlanner.applyRoute(chain[0], sync.copy(type = MessageType.MESSAGE.value, ttl = 1u))
            assertEquals(2u.toUByte(), oneHop.version)
            assertEquals(listOf(chain[1]), oneHop.route?.map { it.toHexString() })
            assertNull(RoutePlanner.applyRoute(chain[0], oneHop.copy(recipientID = hex(chain[3]))).route)

            val sevenHop = sync.copy(type = MessageType.MESSAGE.value, recipientID = hex(chain[8]), ttl = 7u)
            val sevenHopResult = RoutePlanner.applyRoute(chain[0], sevenHop)
            assertEquals(2u.toUByte(), sevenHopResult.version)
            assertEquals(chain.subList(1, 8), sevenHopResult.route?.map { it.toHexString() })
            assertEquals(chain.subList(1, 8), RoutePlanner.applyRoute(chain[0], sevenHop.copy(ttl = 10u)).route?.map { it.toHexString() })
            assertNull(RoutePlanner.applyRoute(chain[0], sevenHop.copy(recipientID = hex(chain[9]), ttl = 10u)).route)

            val broadcast = sevenHop.copy(recipientID = SpecialRecipients.BROADCAST)
            assertEquals(broadcast, RoutePlanner.applyRoute(chain[0], broadcast))
            val noRecipient = sevenHop.copy(recipientID = null)
            assertEquals(noRecipient, RoutePlanner.applyRoute(chain[0], noRecipient))
        }
    }

    @Test
    fun `RoutePlanner shortestPath enforces maxRelays boundaries and graph rules`() {
        val chain = (0..9).map { "n$it" }
        withLinearGraph(chain) {
            assertEquals(chain.subList(0, 9), RoutePlanner.shortestPath("n0", "n8"))
            assertNull(RoutePlanner.shortestPath("n0", "n9"))
            assertEquals(chain, RoutePlanner.shortestPath("n0", "n9", maxRelays = 8))
            assertEquals(listOf("n0"), RoutePlanner.shortestPath("n0", "n0", maxRelays = 0))
            assertEquals(listOf("n0", "n1"), RoutePlanner.shortestPath("n0", "n1", maxRelays = 0))
            assertNull(RoutePlanner.shortestPath("n0", "n2", maxRelays = 0))
            assertNull(RoutePlanner.shortestPath("n0", "n1", maxRelays = -1))
        }
        MeshGraphService.resetForTesting()
        try {
            val graph = MeshGraphService.getInstance()
            // Unconfirmed shortcut s->t, cycles s-x-a-s & a-b-c-a, confirmed s->a->b->t (2 relays), disconnected d1-d2
            mapOf(
                "s" to listOf("a", "x", "t"), "x" to listOf("s", "a"), "a" to listOf("s", "x", "b", "c"),
                "c" to listOf("a", "b"), "b" to listOf("a", "c", "t"), "t" to listOf("b"),
                "d1" to listOf("d2"), "d2" to listOf("d1")
            ).forEach { (id, neighbors) -> graph.updateFromAnnouncement(id, id, neighbors, 100uL) }
            assertNull(RoutePlanner.shortestPath("s", "t", maxRelays = 1))
            assertEquals(listOf("s", "a", "b", "t"), RoutePlanner.shortestPath("s", "t", maxRelays = 2))
            assertNull(RoutePlanner.shortestPath("s", "d1", maxRelays = 7))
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
