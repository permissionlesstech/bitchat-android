package com.bitchat.android.bridge

import com.bitchat.android.mesh.BridgeOutboundPolicy
import com.bitchat.android.mesh.MeshBridgeTraffic
import com.bitchat.android.mesh.MeshBridgeTrafficHandler
import com.bitchat.android.mesh.PacketProcessor
import com.bitchat.android.mesh.PacketProcessorDelegate
import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.model.NostrCarrierPacket
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class BridgePacketRoutingTest {

    @After
    fun tearDown() {
        MeshBridgeTraffic.handler = null
    }

    @Test
    fun packetProcessorRoutesDirectedBroadcastAndRelayedNostrCarriers() = runBlocking {
        val myPeerId = "1111111111111111"
        val senderPeerId = "2222222222222222"
        val otherGatewayId = "3333333333333333"

        val handled = CopyOnWriteArrayList<Pair<Boolean, ByteArray>>()
        val relayed = CopyOnWriteArrayList<BitchatPacket>()

        val processor = PacketProcessor(myPeerID = myPeerId, dispatcher = Dispatchers.Unconfined)
        processor.delegate = object : PacketProcessorDelegate {
            override fun validatePacketSecurity(packet: BitchatPacket, peerID: String): Boolean = true
            override fun updatePeerLastSeen(peerID: String) = Unit
            override fun getPeerNickname(peerID: String): String? = null
            override fun getNetworkSize(): Int = 2
            override fun getBroadcastRecipient(): ByteArray = SpecialRecipients.BROADCAST
            override suspend fun handleNoiseHandshake(routed: RoutedPacket): Boolean = false
            override suspend fun handleNoiseEncrypted(routed: RoutedPacket): Boolean = false
            override suspend fun handleAnnounce(routed: RoutedPacket): Boolean = false
            override suspend fun handleMessage(routed: RoutedPacket) = Unit
            override suspend fun handleLeave(routed: RoutedPacket) = Unit
            override fun handleFragment(packet: BitchatPacket): BitchatPacket? = null
            override fun handleRequestSync(routed: RoutedPacket) = Unit
            override fun sendAnnouncementToPeer(peerID: String) = Unit
            override fun sendToPeer(peerID: String, routed: RoutedPacket): Boolean = false
            override fun relayPacket(routed: RoutedPacket) {
                relayed += routed.packet
            }
            override suspend fun handleNostrCarrier(
                routed: RoutedPacket,
                directedToUs: Boolean
            ): Boolean {
                handled += directedToUs to routed.packet.payload
                return true
            }
        }

        val payload = requireNotNull(
            NostrCarrierPacket.create(
                NostrCarrierPacket.Direction.TO_GATEWAY,
                "u4pruy",
                """{"id":"abc","kind":20000}""".toByteArray(Charsets.UTF_8)
            )
        ).encode()

        // 1. Directed to us -> handled with directedToUs=true, NOT relayed.
        processor.processPacket(
            RoutedPacket(
                packet = BitchatPacket(
                    version = 1u,
                    type = MessageType.NOSTR_CARRIER.value,
                    senderID = hex(senderPeerId),
                    recipientID = hex(myPeerId),
                    timestamp = 1_700_000_000_000uL,
                    payload = payload,
                    signature = null,
                    ttl = 5u
                ),
                peerID = senderPeerId
            )
        )

        // 2. Directed to another gateway -> NOT handled locally, MUST be relayed!
        processor.processPacket(
            RoutedPacket(
                packet = BitchatPacket(
                    version = 1u,
                    type = MessageType.NOSTR_CARRIER.value,
                    senderID = hex(senderPeerId),
                    recipientID = hex(otherGatewayId),
                    timestamp = 1_700_000_000_001uL,
                    payload = payload,
                    signature = null,
                    ttl = 5u
                ),
                peerID = senderPeerId
            )
        )

        // 3. Broadcast FROM_GATEWAY -> handled with directedToUs=false AND relayed!
        val broadcastPayload = requireNotNull(
            NostrCarrierPacket.create(
                NostrCarrierPacket.Direction.FROM_GATEWAY,
                "u4pruy",
                """{"id":"def","kind":20000}""".toByteArray(Charsets.UTF_8)
            )
        ).encode()
        processor.processPacket(
            RoutedPacket(
                packet = BitchatPacket(
                    version = 1u,
                    type = MessageType.NOSTR_CARRIER.value,
                    senderID = hex(senderPeerId),
                    recipientID = SpecialRecipients.BROADCAST,
                    timestamp = 1_700_000_000_002uL,
                    payload = broadcastPayload,
                    signature = null,
                    ttl = 5u
                ),
                peerID = senderPeerId
            )
        )

        delay(100)
        processor.shutdown()

        assertEquals(2, handled.size)
        assertTrue(handled[0].first)
        assertFalse(handled[1].first)
        assertEquals(2, relayed.size)
    }

    @Test
    fun unverifiedBroadcastCarrierIsNeitherRelayedNorRefreshesLiveness() = runBlocking {
        val myPeerId = "1111111111111111"
        val senderPeerId = "2222222222222222"
        val lastSeenCalls = AtomicInteger(0)
        val relayed = CopyOnWriteArrayList<BitchatPacket>()
        var verifyResult = false

        val processor = PacketProcessor(myPeerID = myPeerId, dispatcher = Dispatchers.Unconfined)
        processor.delegate = object : PacketProcessorDelegate {
            override fun validatePacketSecurity(packet: BitchatPacket, peerID: String): Boolean = true
            override fun updatePeerLastSeen(peerID: String) {
                lastSeenCalls.incrementAndGet()
            }
            override fun getPeerNickname(peerID: String): String? = null
            override fun getNetworkSize(): Int = 2
            override fun getBroadcastRecipient(): ByteArray = SpecialRecipients.BROADCAST
            override suspend fun handleNoiseHandshake(routed: RoutedPacket): Boolean = false
            override suspend fun handleNoiseEncrypted(routed: RoutedPacket): Boolean = false
            override suspend fun handleAnnounce(routed: RoutedPacket): Boolean = false
            override suspend fun handleMessage(routed: RoutedPacket) = Unit
            override suspend fun handleLeave(routed: RoutedPacket) = Unit
            override fun handleFragment(packet: BitchatPacket): BitchatPacket? = null
            override fun handleRequestSync(routed: RoutedPacket) = Unit
            override fun sendAnnouncementToPeer(peerID: String) = Unit
            override fun sendToPeer(peerID: String, routed: RoutedPacket): Boolean = false
            override fun relayPacket(routed: RoutedPacket) {
                relayed += routed.packet
            }
            override suspend fun handleNostrCarrier(
                routed: RoutedPacket,
                directedToUs: Boolean
            ): Boolean {
                // Simulate async verification gate completing before verdict returns.
                delay(10)
                return verifyResult
            }
        }

        val payload = requireNotNull(
            NostrCarrierPacket.create(
                NostrCarrierPacket.Direction.FROM_GATEWAY,
                "u4pruy",
                """{"id":"forged","kind":20000}""".toByteArray(Charsets.UTF_8)
            )
        ).encode()

        // 1. Forged/rejected broadcast carrier -> must NOT update lastSeen and must NOT relay.
        processor.processPacket(
            RoutedPacket(
                packet = BitchatPacket(
                    version = 1u,
                    type = MessageType.NOSTR_CARRIER.value,
                    senderID = hex(senderPeerId),
                    recipientID = SpecialRecipients.BROADCAST,
                    timestamp = 1_700_000_000_010uL,
                    payload = payload,
                    signature = null,
                    ttl = 5u
                ),
                peerID = senderPeerId
            )
        )
        delay(50)
        assertEquals(0, lastSeenCalls.get())
        assertTrue(relayed.isEmpty())

        // 2. Verified broadcast carrier -> updates lastSeen AND relays.
        verifyResult = true
        processor.processPacket(
            RoutedPacket(
                packet = BitchatPacket(
                    version = 1u,
                    type = MessageType.NOSTR_CARRIER.value,
                    senderID = hex(senderPeerId),
                    recipientID = SpecialRecipients.BROADCAST,
                    timestamp = 1_700_000_000_011uL,
                    payload = payload,
                    signature = null,
                    ttl = 5u
                ),
                peerID = senderPeerId
            )
        )
        delay(50)
        processor.shutdown()
        assertEquals(1, lastSeenCalls.get())
        assertEquals(1, relayed.size)
    }

    @Test
    fun directedCarrierForAnotherPeerFailsClosedOnInvalidTlvDirectionOrGeohash() = runBlocking {
        val myPeerId = "1111111111111111"
        val senderPeerId = "2222222222222222"
        val otherGatewayId = "3333333333333333"
        val lastSeenCalls = AtomicInteger(0)
        val relayed = CopyOnWriteArrayList<BitchatPacket>()

        val processor = PacketProcessor(myPeerID = myPeerId, dispatcher = Dispatchers.Unconfined)
        processor.delegate = object : PacketProcessorDelegate {
            override fun validatePacketSecurity(packet: BitchatPacket, peerID: String): Boolean = true
            override fun updatePeerLastSeen(peerID: String) {
                lastSeenCalls.incrementAndGet()
            }
            override fun getPeerNickname(peerID: String): String? = null
            override fun getNetworkSize(): Int = 2
            override fun getBroadcastRecipient(): ByteArray = SpecialRecipients.BROADCAST
            override suspend fun handleNoiseHandshake(routed: RoutedPacket): Boolean = false
            override suspend fun handleNoiseEncrypted(routed: RoutedPacket): Boolean = false
            override suspend fun handleAnnounce(routed: RoutedPacket): Boolean = false
            override suspend fun handleMessage(routed: RoutedPacket) = Unit
            override suspend fun handleLeave(routed: RoutedPacket) = Unit
            override fun handleFragment(packet: BitchatPacket): BitchatPacket? = null
            override fun handleRequestSync(routed: RoutedPacket) = Unit
            override fun sendAnnouncementToPeer(peerID: String) = Unit
            override fun sendToPeer(peerID: String, routed: RoutedPacket): Boolean = false
            override fun relayPacket(routed: RoutedPacket) {
                relayed += routed.packet
            }
        }

        fun sendDirected(payload: ByteArray, ts: ULong) {
            processor.processPacket(
                RoutedPacket(
                    packet = BitchatPacket(
                        version = 1u,
                        type = MessageType.NOSTR_CARRIER.value,
                        senderID = hex(senderPeerId),
                        recipientID = hex(otherGatewayId),
                        timestamp = ts,
                        payload = payload,
                        signature = null,
                        ttl = 5u
                    ),
                    peerID = senderPeerId
                )
            )
        }

        // Garbage bytes -> rejected.
        sendDirected(byteArrayOf(0x01, 0x02, 0x03), 1_700_000_000_100uL)
        // Broadcast-direction FROM_GATEWAY sent as directed -> rejected.
        sendDirected(
            requireNotNull(
                NostrCarrierPacket.create(
                    NostrCarrierPacket.Direction.FROM_GATEWAY,
                    "u4pruy",
                    """{"id":"bad-dir"}""".toByteArray(Charsets.UTF_8)
                )
            ).encode(),
            1_700_000_000_101uL
        )
        // Invalid uppercase geohash -> rejected.
        sendDirected(
            requireNotNull(
                NostrCarrierPacket.create(
                    NostrCarrierPacket.Direction.TO_GATEWAY,
                    "U4PRUY",
                    """{"id":"bad-gh"}""".toByteArray(Charsets.UTF_8)
                )
            ).encode(),
            1_700_000_000_102uL
        )
        // Non-precision-6 TO_BRIDGE -> rejected.
        sendDirected(
            requireNotNull(
                NostrCarrierPacket.create(
                    NostrCarrierPacket.Direction.TO_BRIDGE,
                    "u4pru",
                    """{"id":"bad-bridge-gh"}""".toByteArray(Charsets.UTF_8)
                )
            ).encode(),
            1_700_000_000_103uL
        )
        delay(50)
        assertEquals(0, lastSeenCalls.get())
        assertTrue(relayed.isEmpty())

        // Valid TO_GATEWAY directed to another gateway -> forwarded.
        sendDirected(
            requireNotNull(
                NostrCarrierPacket.create(
                    NostrCarrierPacket.Direction.TO_GATEWAY,
                    "u4pruy",
                    """{"id":"ok-dir"}""".toByteArray(Charsets.UTF_8)
                )
            ).encode(),
            1_700_000_000_104uL
        )
        delay(50)
        processor.shutdown()
        assertEquals(1, lastSeenCalls.get())
        assertEquals(1, relayed.size)
    }

    @Test
    fun boundedCarrierQueueClearUnblocksPendingVerificationsWithFalse() = runBlocking {
        val droppedResults = CopyOnWriteArrayList<CompletableDeferred<Boolean>>()
        val queue = BoundedCarrierQueue<CompletableDeferred<Boolean>>(
            maxPackets = 2,
            maxBytes = 1024,
            onDrop = { it.complete(false) }
        )
        val d1 = CompletableDeferred<Boolean>()
        val d2 = CompletableDeferred<Boolean>()
        val d3 = CompletableDeferred<Boolean>()

        assertTrue(queue.tryEnqueue(d1, 100))
        assertTrue(queue.tryEnqueue(d2, 100))
        // Saturated queue fails closed.
        assertFalse(queue.tryEnqueue(d3, 100))

        val waiter1 = launch {
            assertFalse(d1.await())
            droppedResults += d1
        }
        val waiter2 = launch {
            assertFalse(d2.await())
            droppedResults += d2
        }

        // Clearing the queue (e.g. panic wipe) completes all queued deferreds with false immediately.
        queue.clear()
        waiter1.join()
        waiter2.join()
        assertEquals(2, droppedResults.size)
        assertEquals(0, queue.currentPendingBytes)
    }

    private fun hex(s: String): ByteArray =
        ByteArray(s.length / 2) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
