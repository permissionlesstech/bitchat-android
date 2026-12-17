package com.bitchat.android.mesh

import com.bitchat.android.model.FragmentPayload
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import java.util.Random

@RunWith(RobolectricTestRunner::class)
class SyncReceiveFragmentPolicyRobolectricTest {
    private val now = 1_800_000_000_000L
    private val sender = "aaaabbbbccccdddd"
    private val neighbor = "1111222233334444"

    // Isolate receive policy with an accepting signature verifier; fragmentation is real.
    private fun accepts(packet: BitchatPacket): Boolean {
        val delegate = mock<SecurityManagerDelegate>()
        whenever(delegate.getPeerInfo(sender)).thenReturn(PeerInfo(
            id = sender, nickname = "Synthetic", isConnected = true,
            isDirectConnection = true, noisePublicKey = null,
            signingPublicKey = ByteArray(32) { 2 }, isVerifiedNickname = true, lastSeen = now
        ))
        whenever(delegate.peerIDForRelayAddress("synthetic-link")).thenReturn(neighbor)
        whenever(delegate.isValidSyncResponse(neighbor)).thenReturn(true)
        val verifier = object : SecurityManagerTest.FakeEncryptionService() {
            override fun verifyEd25519Signature(signature: ByteArray, data: ByteArray,
                                                publicKeyBytes: ByteArray) = true
        }
        val manager = SecurityManager(verifier, "ffffffffffffffff") { now }
        manager.delegate = delegate
        return try { manager.validatePacket(packet, sender, "synthetic-link") }
        finally { manager.shutdown() }
    }

    @Test
    fun `fragmentation must not turn an old unmarked live packet into legacy history`() {
        val original = BitchatPacket(
            type = MessageType.MESSAGE.value,
            senderID = MeshPacketUtils.hexStringToByteArray(sender), recipientID = null,
            timestamp = (now - 3_600_000L).toULong(),
            payload = ByteArray(4000).also { Random(854925L).nextBytes(it) },
            signature = ByteArray(64) { 0x55 }, ttl = 7u, isRSR = false
        )
        val fragmenter = FragmentManager()
        val receiver = FragmentManager()
        try {
            assertFalse("Direct old live packet rejects", accepts(original))
            assertTrue("Legacy requested history passes the test verifier", accepts(original.copy(ttl = 0u)))
            val fragments = fragmenter.createFragments(original)
            assertTrue("Exercise multiple wire fragments", fragments.size > 1)
            var restored: BitchatPacket? = null
            for (fragment in fragments) {
                val wire = BitchatPacket.fromBinaryData(fragment.toBinaryData()!!)!!
                receiver.handleFragment(wire)?.let { restored = it }
            }
            val reassembled = requireNotNull(restored)
            assertArrayEquals(original.payload, reassembled.payload)
            assertFalse("Preserving original TTL rejects the same reassembled data",
                accepts(reassembled.copy(ttl = original.ttl)))
            assertFalse("Reassembly must not grant the legacy exception", accepts(reassembled))
        } finally { fragmenter.shutdown(); receiver.shutdown() }
    }
    @Test
    fun `fragmented requested history retains marked and legacy acceptance`() {
        for (marked in listOf(false, true)) {
            val original = BitchatPacket(
                type = MessageType.MESSAGE.value,
                senderID = MeshPacketUtils.hexStringToByteArray(sender), recipientID = null,
                timestamp = (now - 3_600_000L).toULong(),
                payload = ByteArray(4000).also { Random(925926L).nextBytes(it) },
                signature = ByteArray(64) { 0x55 },
                ttl = 0u, isRSR = marked
            )
            val fragmenter = FragmentManager()
            val receiver = FragmentManager()
            try {
                val fragments = fragmenter.createFragments(original)
                assertTrue(fragments.size > 1)
                var restored: BitchatPacket? = null
                for (fragment in fragments) {
                    val wire = BitchatPacket.fromBinaryData(fragment.toBinaryData()!!)!!
                    receiver.handleFragment(wire)?.let { restored = it }
                }
                val reassembled = requireNotNull(restored)
                assertEquals(0u.toUByte(), reassembled.ttl)
                assertEquals(original.ttl, reassembled.reassembledOriginalTtl)
                assertTrue("Requested history remains eligible, marked=$marked", accepts(reassembled))
            } finally { fragmenter.shutdown(); receiver.shutdown() }
        }
    }

    @Test
    fun `fragmentation must not turn a non-zero TTL marked packet into accepted history`() {
        val original = BitchatPacket(
            type = MessageType.MESSAGE.value,
            senderID = MeshPacketUtils.hexStringToByteArray(sender), recipientID = null,
            timestamp = (now - 3_600_000L).toULong(),
            payload = ByteArray(4000).also { Random(948948L).nextBytes(it) },
            signature = ByteArray(64) { 0x55 }, ttl = 7u, isRSR = true
        )
        val fragmenter = FragmentManager()
        val receiver = FragmentManager()
        try {
            assertFalse("Direct non-zero TTL RSR packet rejects", accepts(original))
            val fragments = fragmenter.createFragments(original)
            assertTrue("Exercise multiple wire fragments", fragments.size > 1)
            var restored: BitchatPacket? = null
            for (fragment in fragments) {
                val wire = BitchatPacket.fromBinaryData(fragment.toBinaryData()!!)!!
                receiver.handleFragment(wire)?.let { restored = it }
            }
            val reassembled = requireNotNull(restored)
            assertEquals(0u.toUByte(), reassembled.ttl)
            assertEquals(7u.toUByte(), reassembled.reassembledOriginalTtl)
            assertFalse("Reassembly must not accept a non-zero TTL marked packet", accepts(reassembled))
        } finally { fragmenter.shutdown(); receiver.shutdown() }
    }

    @Test
    fun `non-zero outer fragment TTL blocks TTL-zero inner history for single and multi-fragment sets`() {
        for (marked in listOf(false, true)) {
            val inner = BitchatPacket(
                type = MessageType.MESSAGE.value,
                senderID = MeshPacketUtils.hexStringToByteArray(sender), recipientID = null,
                timestamp = (now - 3_600_000L).toULong(),
                payload = ByteArray(1000).also { Random(777L).nextBytes(it) },
                signature = ByteArray(64) { 0x55 }, ttl = 0u, isRSR = marked
            )
            val fragmenter = FragmentManager()
            val receiver = FragmentManager()
            try {
                // Multi-fragment split-TTL: first fragment has outer TTL=7, completing fragment has outer TTL=0.
                val fragments = fragmenter.createFragments(inner)
                assertTrue(fragments.size > 1)
                var restored: BitchatPacket? = null
                fragments.forEachIndexed { idx, fragment ->
                    val outer = fragment.copy(ttl = if (idx == 0) 7u else 0u, isRSR = false)
                    val wire = BitchatPacket.fromBinaryData(outer.toBinaryData()!!)!!
                    receiver.handleFragment(wire)?.let { restored = it }
                }
                val reassembled = requireNotNull(restored)
                assertEquals(7u.toUByte(), reassembled.reassembledOriginalTtl)
                assertFalse("Split-TTL outer fragment must not admit inner TTL=0 history, marked=$marked", accepts(reassembled))

                // Single-fragment wrapper (total=1) with outer TTL=7 around inner TTL=0.
                val encodedInner = inner.toBinaryData(padding = false)!!
                val singleFrag = BitchatPacket(
                    type = MessageType.FRAGMENT.value,
                    senderID = MeshPacketUtils.hexStringToByteArray(sender),
                    timestamp = inner.timestamp,
                    payload = FragmentPayload(
                        fragmentID = ByteArray(8) { 0x42 },
                        index = 0,
                        total = 1,
                        originalType = inner.type,
                        data = encodedInner
                    ).encode(),
                    ttl = 7u,
                    isRSR = false
                )
                val singleReassembled = requireNotNull(
                    receiver.handleFragment(BitchatPacket.fromBinaryData(singleFrag.toBinaryData()!!)!!)
                )
                assertEquals(7u.toUByte(), singleReassembled.reassembledOriginalTtl)
                assertFalse("Single outer TTL=7 fragment must not admit inner TTL=0 history, marked=$marked", accepts(singleReassembled))
            } finally { fragmenter.shutdown(); receiver.shutdown() }
        }
    }

    @Test
    fun `packet processor suppresses outer fragment relay for rejected or RSR inner packets`() = runBlocking {
        val delegate = mock<SecurityManagerDelegate>()
        whenever(delegate.getPeerInfo(sender)).thenReturn(PeerInfo(
            id = sender, nickname = "Synthetic", isConnected = true,
            isDirectConnection = true, noisePublicKey = null,
            signingPublicKey = ByteArray(32) { 2 }, isVerifiedNickname = true, lastSeen = now
        ))
        whenever(delegate.peerIDForRelayAddress("synthetic-link")).thenReturn(neighbor)
        whenever(delegate.isValidSyncResponse(neighbor)).thenReturn(true)
        val verifier = object : SecurityManagerTest.FakeEncryptionService() {
            override fun verifyEd25519Signature(signature: ByteArray, data: ByteArray, publicKeyBytes: ByteArray) = true
        }
        val security = SecurityManager(verifier, "ffffffffffffffff") { now }
        security.delegate = delegate
        val fragments = FragmentManager()
        val processor = PacketProcessor("ffffffffffffffff")
        val procDelegate = mock<PacketProcessorDelegate>()
        val delivered = mutableListOf<BitchatPacket>()
        val relayed = mutableListOf<BitchatPacket>()
        val controlRelayed = CompletableDeferred<Unit>()
        whenever(procDelegate.getNetworkSize()).thenReturn(2)
        whenever(procDelegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        whenever(procDelegate.validatePacketSecurity(any(), any(), anyOrNull())).thenAnswer {
            security.validatePacket(it.getArgument(0), it.getArgument(1), it.getArgument(2))
        }
        whenever(procDelegate.handleFragment(any())).thenAnswer {
            fragments.handleFragment(it.getArgument(0))
        }
        doAnswer {
            delivered += it.getArgument<RoutedPacket>(0).packet
            Unit
        }.whenever(procDelegate).handleMessage(any())
        doAnswer {
            val pkt = it.getArgument<RoutedPacket>(0).packet
            relayed += pkt
            if (pkt.type == MessageType.FRAGMENT.value && pkt.payload.isNotEmpty() && pkt.payload[0] == 0x72.toByte()) {
                controlRelayed.complete(Unit)
            }
            Unit
        }.whenever(procDelegate).relayPacket(any())
        processor.delegate = procDelegate
        try {
            val staleInner = BitchatPacket(
                type = MessageType.MESSAGE.value,
                senderID = MeshPacketUtils.hexStringToByteArray(sender), recipientID = null,
                timestamp = (now - 3_600_000L).toULong(),
                payload = "old relayed history".toByteArray(),
                signature = ByteArray(64) { 0x55 }, ttl = 0u, isRSR = true
            )
            val staleOuterFrag = BitchatPacket(
                type = MessageType.FRAGMENT.value,
                senderID = MeshPacketUtils.hexStringToByteArray(sender),
                timestamp = staleInner.timestamp,
                payload = FragmentPayload(
                    fragmentID = ByteArray(8) { 0x71 },
                    index = 0,
                    total = 1,
                    originalType = staleInner.type,
                    data = staleInner.toBinaryData(padding = false)!!
                ).encode(),
                ttl = 7u,
                isRSR = false
            )
            // Positive control on the same FIFO peer worker: fresh non-RSR ttl=7 fragment IS delivered and relayed.
            val freshInner = BitchatPacket(
                type = MessageType.MESSAGE.value,
                senderID = MeshPacketUtils.hexStringToByteArray(sender), recipientID = null,
                timestamp = now.toULong(),
                payload = "fresh live message".toByteArray(),
                signature = ByteArray(64) { 0x56 }, ttl = 7u, isRSR = false
            )
            val freshOuterFrag = BitchatPacket(
                type = MessageType.FRAGMENT.value,
                senderID = MeshPacketUtils.hexStringToByteArray(sender),
                timestamp = freshInner.timestamp,
                payload = FragmentPayload(
                    fragmentID = ByteArray(8) { 0x72 },
                    index = 0,
                    total = 1,
                    originalType = freshInner.type,
                    data = freshInner.toBinaryData(padding = false)!!
                ).encode(),
                ttl = 7u,
                isRSR = false
            )
            processor.processPacket(RoutedPacket(staleOuterFrag, sender, "synthetic-link"))
            processor.processPacket(RoutedPacket(freshOuterFrag, sender, "synthetic-link"))
            withTimeout(5_000) { controlRelayed.await() }
            assertEquals(1, delivered.size)
            assertArrayEquals(freshInner.payload, delivered.single().payload)
            assertEquals(1, relayed.size)
            assertEquals(0x72.toByte(), relayed.single().payload[0])
        } finally {
            processor.shutdown()
            fragments.shutdown()
            security.shutdown()
        }
    }

    @Test
    fun `reassembly classification metadata changes neither wire bytes nor signing preimage`() {
        val packet = BitchatPacket(
            type = MessageType.MESSAGE.value,
            senderID = MeshPacketUtils.hexStringToByteArray(sender), recipientID = null,
            timestamp = now.toULong(), payload = byteArrayOf(1, 2, 3),
            signature = ByteArray(64) { 0x55 }, ttl = 0u
        )
        val classified = packet.copy(reassembledOriginalTtl = 7u)
        assertArrayEquals(packet.toBinaryData(), classified.toBinaryData())
        assertArrayEquals(packet.toBinaryDataForSigning(), classified.toBinaryDataForSigning())
        assertEquals(packet, classified)
        assertEquals(packet.hashCode(), classified.hashCode())
        assertNull(BitchatPacket.fromBinaryData(classified.toBinaryData()!!)!!.reassembledOriginalTtl)
    }

}
