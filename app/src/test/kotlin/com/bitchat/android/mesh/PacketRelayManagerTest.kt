
package com.bitchat.android.mesh

import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.timeout
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@ExperimentalCoroutinesApi
class PacketRelayManagerTest {

    private lateinit var packetRelayManager: PacketRelayManager
    private val delegate: PacketRelayManagerDelegate = mock()

    private val myPeerID = "1111111111111111"
    private val otherPeerID = "2222222222222222"
    private val nextHopPeerID = "3333333333333333"
    private val finalRecipientID = "4444444444444444"

    @Before
    fun setUp() {
        packetRelayManager = PacketRelayManager(myPeerID)
        packetRelayManager.delegate = delegate
        whenever(delegate.getNetworkSize()).thenReturn(10)
        whenever(delegate.getBroadcastRecipient()).thenReturn(byteArrayOf(0,0,0,0,0,0,0,0))
    }

    @After
    fun tearDown() {
        packetRelayManager.shutdown()
    }

    private fun createPacket(route: List<ByteArray>?, recipient: String? = null): BitchatPacket {
        return BitchatPacket(
            type = MessageType.MESSAGE.value,
            senderID = hexStringToPeerBytes(otherPeerID),
            recipientID = recipient?.let { hexStringToPeerBytes(it) },
            timestamp = System.currentTimeMillis().toULong(),
            payload = "hello".toByteArray(),
            ttl = 5u,
            route = route
        )
    }

    @Test
    fun `low TTL relay obtains network size once`() = runTest {
        val packet = createPacket(null).copy(ttl = 3u)

        packetRelayManager.handlePacketRelay(RoutedPacket(packet, otherPeerID))

        verify(delegate).getNetworkSize()
        verify(delegate).broadcastPacket(any())
    }

    @Test
    fun `packet with duplicate hops is dropped`() = runTest {
        val route = listOf(
            hexStringToPeerBytes(nextHopPeerID),
            hexStringToPeerBytes(nextHopPeerID)
        )
        val packet = createPacket(route)
        val routedPacket = RoutedPacket(packet, otherPeerID)

        packetRelayManager.handlePacketRelay(routedPacket)

        verify(delegate, never()).sendToPeer(any(), any())
        verify(delegate, never()).broadcastPacket(any())
    }

    @Test
    fun `valid source-routed packet is relayed to next hop`() = runTest {
        val route = listOf(
            hexStringToPeerBytes(myPeerID),
            hexStringToPeerBytes(nextHopPeerID)
        )
        val packet = createPacket(route, finalRecipientID)
        val routedPacket = RoutedPacket(packet, otherPeerID)
        whenever(delegate.sendToPeer(any(), any())).thenReturn(true)

        packetRelayManager.handlePacketRelay(routedPacket)

        verify(delegate).sendToPeer(org.mockito.kotlin.eq(nextHopPeerID), any())
        verify(delegate, never()).broadcastPacket(any())
    }

    @Test
    fun `last hop does not relay further`() = runTest {
        val route = listOf(
            hexStringToPeerBytes(myPeerID)
        )
        val packet = createPacket(route, finalRecipientID)
        val routedPacket = RoutedPacket(packet, otherPeerID)
        whenever(delegate.sendToPeer(any(), any())).thenReturn(true)

        packetRelayManager.handlePacketRelay(routedPacket)

        verify(delegate).sendToPeer(org.mockito.kotlin.eq(finalRecipientID), any())
        verify(delegate, never()).broadcastPacket(any())
    }
    
    @Test
    fun `packet with empty route is broadcast`() = runTest {
        val packet = createPacket(null)
        val routedPacket = RoutedPacket(packet, otherPeerID)

        packetRelayManager.handlePacketRelay(routedPacket)

        verify(delegate, never()).sendToPeer(any(), any())
        verify(delegate).broadcastPacket(any())
    }

    @Test
    fun `public VIDEO_FRAME relay clamps TTL to 0 for 2-hop maximum even from high-TTL sender`(): Unit = runBlocking {
        val videoPacket = BitchatPacket(
            type = MessageType.VIDEO_FRAME.value,
            senderID = hexStringToPeerBytes(otherPeerID),
            recipientID = byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0),
            timestamp = System.currentTimeMillis().toULong(),
            payload = ByteArray(24) { it.toByte() },
            ttl = 7u
        )

        packetRelayManager.handlePacketRelay(RoutedPacket(videoPacket, otherPeerID))

        val captor = argumentCaptor<RoutedPacket>()
        verify(delegate, timeout(500)).broadcastPacket(captor.capture())
        assertEquals(0u.toUByte(), captor.firstValue.packet.ttl)
    }

    @Test
    fun `public VIDEO_FRAME arriving with TTL 0 stops after 2 hops`(): Unit = runBlocking {
        val secondHopPacket = BitchatPacket(
            type = MessageType.VIDEO_FRAME.value,
            senderID = hexStringToPeerBytes(otherPeerID),
            recipientID = byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0),
            timestamp = System.currentTimeMillis().toULong(),
            payload = ByteArray(24) { it.toByte() },
            ttl = 0u
        )

        packetRelayManager.handlePacketRelay(RoutedPacket(secondHopPacket, otherPeerID))

        verify(delegate, never()).broadcastPacket(any())
        verify(delegate, never()).sendToPeer(any(), any())
    }

    @Test
    fun `source-routed packet with TTL 7 forwards to the destination through 7 relays at TTL 0 and drops at relay 8`() = runTest {
        val relays = (1..8).map { "a00000000000000$it" }
        val destination = "b000000000000000"

        // 7 intermediates: relay 7 decrements TTL from 1 to 0 and forwards to destination
        var current = BitchatPacket(
            version = 2u,
            type = MessageType.MESSAGE.value,
            senderID = hexStringToPeerBytes(otherPeerID),
            recipientID = hexStringToPeerBytes(destination),
            timestamp = 1_700_000_000_000uL,
            payload = "hello".toByteArray(),
            ttl = 7u,
            route = relays.take(7).map(::hexStringToPeerBytes)
        )
        var prevHop = otherPeerID
        for (idx in 0 until 7) {
            val hopDelegate: PacketRelayManagerDelegate = mock()
            whenever(hopDelegate.getNetworkSize()).thenReturn(10)
            whenever(hopDelegate.getBroadcastRecipient()).thenReturn(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0))
            whenever(hopDelegate.sendToPeer(any(), any())).thenReturn(true)
            val relay = PacketRelayManager(relays[idx]).also { it.delegate = hopDelegate }
            try {
                relay.handlePacketRelay(RoutedPacket(current, prevHop))
                val captor = argumentCaptor<RoutedPacket>()
                val expectedNext = if (idx < 6) relays[idx + 1] else destination
                verify(hopDelegate).sendToPeer(org.mockito.kotlin.eq(expectedNext), captor.capture())
                verify(hopDelegate, never()).broadcastPacket(any())
                current = captor.firstValue.packet
                assertEquals((6 - idx).toUByte(), current.ttl)
                prevHop = relays[idx]
            } finally {
                relay.shutdown()
            }
        }
        assertEquals(0u.toUByte(), current.ttl)

        // 8th intermediate receives TTL 0 and drops without forwarding
        val eighthDelegate: PacketRelayManagerDelegate = mock()
        whenever(eighthDelegate.getNetworkSize()).thenReturn(10)
        whenever(eighthDelegate.getBroadcastRecipient()).thenReturn(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0))
        whenever(eighthDelegate.sendToPeer(any(), any())).thenReturn(true)
        val eighthRelay = PacketRelayManager(relays[7]).also { it.delegate = eighthDelegate }
        try {
            val eightHopPacket = current.copy(route = relays.map(::hexStringToPeerBytes))
            eighthRelay.handlePacketRelay(RoutedPacket(eightHopPacket, relays[6]))
            verify(eighthDelegate, never()).sendToPeer(any(), any())
            verify(eighthDelegate, never()).broadcastPacket(any())
        } finally {
            eighthRelay.shutdown()
        }
    }

    private fun hexStringToPeerBytes(hex: String): ByteArray {
        val result = ByteArray(8)
        var idx = 0
        var out = 0
        while (idx + 1 < hex.length && out < 8) {
            val b = hex.substring(idx, idx + 2).toIntOrNull(16)?.toByte() ?: 0
            result[out++] = b
            idx += 2
        }
        return result
    }
}
