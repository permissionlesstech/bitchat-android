package com.bitchat.android.mesh

import android.os.Build
import com.bitchat.android.model.FragmentPayload
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.RelayOnlyMessageTypes
import com.bitchat.android.protocol.SpecialRecipients
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs the real SecurityManager and PacketProcessor/PacketRelayManager; only the
 * radio ([PacketProcessorDelegate.relayPacket]) is captured.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class UnknownPacketTypeRelayTest {

    private val myPeerId = "1111222233334444"
    private val strangerPeerId = "aaaabbbbccccdddd" // never announced to us

    private val relayed = CopyOnWriteArrayList<BitchatPacket>()
    private val lastSeenCalls = AtomicInteger(0)

    private fun node(): PacketProcessor {
        val security = SecurityManager(SecurityManagerTest.FakeEncryptionService(), myPeerId)
        return PacketProcessor(myPeerID = myPeerId, dispatcher = Dispatchers.Unconfined).apply {
            delegate = object : PacketProcessorDelegate {
                override fun validatePacketSecurity(packet: BitchatPacket, peerID: String) =
                    security.validatePacket(packet, peerID)
                override fun updatePeerLastSeen(peerID: String) { lastSeenCalls.incrementAndGet() }
                override fun getPeerNickname(peerID: String): String? = null
                override fun getNetworkSize(): Int = 2
                override fun getBroadcastRecipient(): ByteArray = SpecialRecipients.BROADCAST
                override suspend fun handleNoiseHandshake(routed: RoutedPacket) = false
                override suspend fun handleNoiseEncrypted(routed: RoutedPacket) = false
                override suspend fun handleAnnounce(routed: RoutedPacket) = false
                override suspend fun handleMessage(routed: RoutedPacket) = Unit
                override suspend fun handleLeave(routed: RoutedPacket) = Unit
                override fun handleFragment(packet: BitchatPacket): BitchatPacket? = null
                override fun handleRequestSync(routed: RoutedPacket) = Unit
                override fun sendAnnouncementToPeer(peerID: String) = Unit
                override fun sendToPeer(peerID: String, routed: RoutedPacket) = false
                override fun relayPacket(routed: RoutedPacket) { relayed += routed.packet }
            }
        }
    }

    private fun packet(type: UByte, recipient: ByteArray, payload: String) = BitchatPacket(
        version = 1u,
        type = type,
        senderID = hex(strangerPeerId),
        recipientID = recipient,
        timestamp = System.currentTimeMillis().toULong(),
        payload = payload.toByteArray(),
        signature = null,
        ttl = 7u
    )

    private fun receive(vararg packets: BitchatPacket) = runBlocking {
        val node = node()
        packets.forEach { node.processPacket(RoutedPacket(it, strangerPeerId)) }
        node.shutdown()
    }

    @Test
    fun unknownTypeIsDroppedWithoutRelayOrLiveness() {
        receive(
            packet(0x7Fu, SpecialRecipients.BROADCAST, "opaque"),
            packet(RelayOnlyMessageTypes.PING, SpecialRecipients.BROADCAST, "control"),
        )

        assertEquals(listOf("control"), relayed.map { String(it.payload) })
        assertEquals("only the control packet refreshes liveness", 1, lastSeenCalls.get())
    }

    @Test
    fun everyIosOnlyTypeIsStillRelayedOnceWithTtlDecremented() {
        val iosOnly = listOf(
            RelayOnlyMessageTypes.COURIER_ENVELOPE,
            RelayOnlyMessageTypes.BOARD_POST,
            RelayOnlyMessageTypes.PREKEY_BUNDLE,
            RelayOnlyMessageTypes.PING,
            RelayOnlyMessageTypes.PONG,
            RelayOnlyMessageTypes.ANNOUNCE_V2,
        )
        val packets = iosOnly.map { packet(it, SpecialRecipients.BROADCAST, "ios-$it") }

        receive(*packets.toTypedArray(), *packets.toTypedArray()) // second copies are duplicates

        assertEquals(iosOnly, relayed.map { it.type })
        relayed.forEach { assertEquals(6u.toUByte(), it.ttl) }
    }

    @Test
    fun iosOnlyTypeAddressedToThisNodeIsNotRelayed() {
        receive(
            packet(RelayOnlyMessageTypes.PING, hex(myPeerId), "for me"),
            packet(RelayOnlyMessageTypes.PONG, SpecialRecipients.BROADCAST, "control"),
        )

        assertEquals(listOf("control"), relayed.map { String(it.payload) })
    }

    @Test
    fun fragmentOfUnknownOriginalTypeIsNotRelayed() {
        fun fragment(originalType: UByte, id: Byte, tag: String) = packet(
            MessageType.FRAGMENT.value,
            SpecialRecipients.BROADCAST,
            "",
        ).copy(payload = FragmentPayload(ByteArray(8) { id }, 0, 2, originalType, tag.toByteArray()).encode())

        receive(
            fragment(0x7Fu, 1, "opaque"),
            fragment(MessageType.MESSAGE.value, 2, "control"),
        )

        assertEquals(listOf(MessageType.MESSAGE.value), relayed.map { FragmentPayload.decode(it.payload)?.originalType })
    }

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
