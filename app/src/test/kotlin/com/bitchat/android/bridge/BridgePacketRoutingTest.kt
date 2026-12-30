package com.bitchat.android.bridge

import com.bitchat.android.mesh.PacketAdmission
import com.bitchat.android.mesh.VerifiedAnnouncement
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
        val relayVerified = CopyOnWriteArrayList<ByteArray>()
        val lastSeenCalls = AtomicInteger(0)
        val relayed = CopyOnWriteArrayList<BitchatPacket>()

        val processor = PacketProcessor(myPeerID = myPeerId, dispatcher = Dispatchers.Unconfined)
        processor.delegate = object : PacketProcessorDelegate {
            override fun admit(packet: BitchatPacket, peerID: String) = PacketAdmission.Accepted()
            override fun updatePeerLastSeen(peerID: String) {
                lastSeenCalls.incrementAndGet()
            }
            override fun getPeerNickname(peerID: String): String? = null
            override fun getNetworkSize(): Int = 2
            override fun getBroadcastRecipient(): ByteArray = SpecialRecipients.BROADCAST
            override suspend fun handleNoiseHandshake(routed: RoutedPacket): Boolean = false
            override suspend fun handleNoiseEncrypted(routed: RoutedPacket): Boolean = false
            override suspend fun handleAnnounce(routed: RoutedPacket, verified: VerifiedAnnouncement?): Boolean = false
            override suspend fun handleMessage(routed: RoutedPacket): Boolean = true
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
            override suspend fun handleNostrCarrierForRelay(routed: RoutedPacket): Boolean {
                relayVerified += routed.packet.payload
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
        assertEquals(1, relayVerified.size)
        assertEquals(2, relayed.size)
        // Unsigned NOSTR_CARRIER outer senderIDs must NEVER refresh peer liveness.
        assertEquals(0, lastSeenCalls.get())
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
            override fun admit(packet: BitchatPacket, peerID: String) = PacketAdmission.Accepted()
            override fun updatePeerLastSeen(peerID: String) {
                lastSeenCalls.incrementAndGet()
            }
            override fun getPeerNickname(peerID: String): String? = null
            override fun getNetworkSize(): Int = 2
            override fun getBroadcastRecipient(): ByteArray = SpecialRecipients.BROADCAST
            override suspend fun handleNoiseHandshake(routed: RoutedPacket): Boolean = false
            override suspend fun handleNoiseEncrypted(routed: RoutedPacket): Boolean = false
            override suspend fun handleAnnounce(routed: RoutedPacket, verified: VerifiedAnnouncement?): Boolean = false
            override suspend fun handleMessage(routed: RoutedPacket): Boolean = true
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

        // 2. Verified broadcast carrier -> relays WITHOUT refreshing unsigned senderID liveness.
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
        assertEquals(0, lastSeenCalls.get())
        assertEquals(1, relayed.size)
    }

    @Test
    fun directedCarrierForAnotherPeerRequiresDelegateRelayVerificationAndNeverRefreshesLiveness() = runBlocking {
        val myPeerId = "1111111111111111"
        val senderPeerId = "2222222222222222"
        val otherGatewayId = "3333333333333333"
        val lastSeenCalls = AtomicInteger(0)
        val relayed = CopyOnWriteArrayList<BitchatPacket>()
        val relayChecks = AtomicInteger(0)
        var relayVerdict = false

        val processor = PacketProcessor(myPeerID = myPeerId, dispatcher = Dispatchers.Unconfined)
        processor.delegate = object : PacketProcessorDelegate {
            override fun admit(packet: BitchatPacket, peerID: String) = PacketAdmission.Accepted()
            override fun updatePeerLastSeen(peerID: String) {
                lastSeenCalls.incrementAndGet()
            }
            override fun getPeerNickname(peerID: String): String? = null
            override fun getNetworkSize(): Int = 2
            override fun getBroadcastRecipient(): ByteArray = SpecialRecipients.BROADCAST
            override suspend fun handleNoiseHandshake(routed: RoutedPacket): Boolean = false
            override suspend fun handleNoiseEncrypted(routed: RoutedPacket): Boolean = false
            override suspend fun handleAnnounce(routed: RoutedPacket, verified: VerifiedAnnouncement?): Boolean = false
            override suspend fun handleMessage(routed: RoutedPacket): Boolean = true
            override suspend fun handleLeave(routed: RoutedPacket) = Unit
            override fun handleFragment(packet: BitchatPacket): BitchatPacket? = null
            override fun handleRequestSync(routed: RoutedPacket) = Unit
            override fun sendAnnouncementToPeer(peerID: String) = Unit
            override fun sendToPeer(peerID: String, routed: RoutedPacket): Boolean = false
            override fun relayPacket(routed: RoutedPacket) {
                relayed += routed.packet
            }
            override suspend fun handleNostrCarrierForRelay(routed: RoutedPacket): Boolean {
                relayChecks.incrementAndGet()
                delay(10)
                return relayVerdict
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

        val payload = requireNotNull(
            NostrCarrierPacket.create(
                NostrCarrierPacket.Direction.TO_GATEWAY,
                "u4pruy",
                """{"id":"forged-directed"}""".toByteArray(Charsets.UTF_8)
            )
        ).encode()

        // 1. Relay verifier rejects (e.g. invalid Schnorr/kind/tag) -> NOT relayed, NO lastSeen.
        sendDirected(payload, 1_700_000_000_100uL)
        delay(50)
        assertEquals(1, relayChecks.get())
        assertEquals(0, lastSeenCalls.get())
        assertTrue(relayed.isEmpty())

        // 2. Relay verifier approves -> relayed, still NO lastSeen.
        relayVerdict = true
        sendDirected(payload, 1_700_000_000_104uL)
        delay(50)
        processor.shutdown()
        assertEquals(2, relayChecks.get())
        assertEquals(0, lastSeenCalls.get())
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
