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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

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

    private fun hex(s: String): ByteArray =
        ByteArray(s.length / 2) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
