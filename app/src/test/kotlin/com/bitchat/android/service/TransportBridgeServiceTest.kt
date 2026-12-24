package com.bitchat.android.service

import android.os.Build
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class TransportBridgeServiceTest {
    private val targetId = "test-${UUID.randomUUID()}"
    private val otherTargetId = "test-${UUID.randomUUID()}"

    @After
    fun tearDown() {
        TransportBridgeService.unregister(targetId)
        TransportBridgeService.unregister(otherTargetId)
    }

    @Test
    fun `bulk packet waits for a slow transport without holding back a fast one`() = runTest {
        val slowLinkHasRoom = CompletableDeferred<Unit>()
        val sent = mutableListOf<String>()
        TransportBridgeService.register(targetId, object : TransportBridgeService.TransportLayer {
            override fun send(packet: RoutedPacket) = Unit
            override suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket) {
                slowLinkHasRoom.await()
                sent += "slow"
            }
        })
        TransportBridgeService.register(otherTargetId, object : TransportBridgeService.TransportLayer {
            override fun send(packet: RoutedPacket) = Unit
            override fun sendToPeer(peerID: String, packet: BitchatPacket) {
                sent += "fast"
            }
        })
        val packet = BitchatPacket(MessageType.MESSAGE.value, 0u, "0101010101010101", byteArrayOf(1))

        val sending = launch { TransportBridgeService.sendBulkToPeerFromLocal("0202020202020202", packet) }
        runCurrent()
        assertEquals(listOf("fast"), sent)
        assertFalse(sending.isCompleted)

        slowLinkHasRoom.complete(Unit)
        runCurrent()
        assertEquals(listOf("fast", "slow"), sent)
        assertTrue(sending.isCompleted)
    }

    @Test
    fun `bridged prepared plan retains exact payloads with decremented TTL`() {
        var captured: RoutedPacket? = null
        TransportBridgeService.register(
            targetId,
            object : TransportBridgeService.TransportLayer {
                override fun send(packet: RoutedPacket) {
                    captured = packet
                }

                override suspend fun sendAndReport(packet: RoutedPacket): Boolean {
                    captured = packet
                    return true
                }
            }
        )
        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.NOISE_ENCRYPTED.value,
            senderID = ByteArray(8) { 1 },
            recipientID = ByteArray(8) { 2 },
            timestamp = System.nanoTime().toULong(),
            payload = byteArrayOf(3, 4, 5),
            signature = ByteArray(64) { 6 },
            ttl = 7u
        )
        val prepared = listOf(
            packet.copy(type = MessageType.FRAGMENT.value, payload = byteArrayOf(10)),
            packet.copy(type = MessageType.FRAGMENT.value, payload = byteArrayOf(11))
        )

        TransportBridgeService.broadcast(
            sourceId = "source-${UUID.randomUUID()}",
            packet = RoutedPacket(packet, preparedPackets = prepared)
        )

        val forwarded = captured
        assertNotNull(forwarded)
        assertEquals(6u.toUByte(), forwarded!!.packet.ttl)
        assertEquals(2, forwarded.preparedPackets?.size)
        forwarded.preparedPackets!!.zip(prepared).forEach { (actual, original) ->
            assertEquals(6u.toUByte(), actual.ttl)
            assertTrue(actual.payload.contentEquals(original.payload))
            assertEquals(original.type, actual.type)
        }
    }

    @Test
    fun `rejected bridge send remains eligible after transport reconnects`() = runTest {
        var transportConnected = false
        var attempts = 0
        TransportBridgeService.register(
            targetId,
            object : TransportBridgeService.TransportLayer {
                override fun send(packet: RoutedPacket) = Unit

                override suspend fun sendAndReport(packet: RoutedPacket): Boolean {
                    attempts += 1
                    return transportConnected
                }
            }
        )
        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.NOISE_ENCRYPTED.value,
            senderID = ByteArray(8) { 1 },
            recipientID = ByteArray(8) { 2 },
            timestamp = System.nanoTime().toULong(),
            payload = byteArrayOf(3, 4, 5),
            signature = ByteArray(64) { 6 },
            ttl = 7u
        )
        val sourceId = "source-${UUID.randomUUID()}"

        assertFalse(
            TransportBridgeService.broadcastAndReport(sourceId, RoutedPacket(packet))
        )
        transportConnected = true
        assertTrue(
            TransportBridgeService.broadcastAndReport(sourceId, RoutedPacket(packet))
        )
        assertEquals(2, attempts)
    }

    @Test
    fun `hasOtherTransportSession reports sessions only on other registered transports`() {
        val peerID = "0102030405060708"
        val sourceId = "source-${UUID.randomUUID()}"
        TransportBridgeService.register(
            targetId,
            object : TransportBridgeService.TransportLayer {
                override fun send(packet: RoutedPacket) = Unit
                override fun hasEstablishedNoiseSession(peerID: String): Boolean = peerID == "0102030405060708"
            }
        )

        assertTrue(TransportBridgeService.hasOtherTransportSession(sourceId, peerID))
        assertFalse(TransportBridgeService.hasOtherTransportSession(targetId, peerID))
        assertFalse(TransportBridgeService.hasOtherTransportSession(sourceId, "1112131415161718"))
    }
}
