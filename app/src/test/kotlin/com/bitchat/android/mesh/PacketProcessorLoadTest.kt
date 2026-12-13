package com.bitchat.android.mesh

import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class PacketProcessorLoadTest {
    @Test
    fun `direct hint waits for suspended peer state on the owner queue without generic effects`() = runTest {
        val processor = PacketProcessor("1111111111111111", StandardTestDispatcher(testScheduler))
        val proof = encryptedState()
        val owner = checkNotNull(proof.peerID)
        val gate = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val base = mock<PacketProcessorDelegate>()
        processor.delegate = object : PacketProcessorDelegate by base {
            override fun getBroadcastRecipient() = ByteArray(8) { -1 }
            override fun validatePacketSecurity(packet: BitchatPacket, peerID: String): Boolean {
                events += "validate ${packet.type}"
                return true
            }
            override suspend fun handleNoiseEncrypted(routed: RoutedPacket): Boolean {
                assertEquals(proof, routed)
                gate.await()
                events += "proof"
                return true
            }
            override fun updatePeerLastSeen(peerID: String) { events += "seen $peerID" }
            override fun relayPacket(routed: RoutedPacket) { events += "relay" }
        }
        try {
            processor.processPacket(proof)
            assertTrue(processor.processDirectPresence(owner, hint()) { events += "hint" })
            runCurrent()
            val validation = "validate ${MessageType.NOISE_ENCRYPTED.value}"
            assertEquals(listOf(validation), events)
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf(validation, "proof", "seen $owner", "hint"), events)
        } finally {
            processor.shutdown()
        }
    }

    @Test
    fun `direct hints share the packet byte and worker budgets and never bypass shutdown`() = runTest {
        val processor = PacketProcessor("1111111111111111", StandardTestDispatcher(testScheduler))
        val owner = "2222222222222222"
        val hint = hint()
        var observed = 0
        fun enqueue() = processor.processDirectPresence(owner, hint) { observed++ }
        try {
            assertFalse(processor.processDirectPresence("", hint) { observed++ })
            assertFalse(processor.processDirectPresence(owner, encryptedState().packet) { observed++ })
            // Fill this worker before its first receive, mixing regular packets and hints.
            processor.processPacket(encryptedState())
            repeat(PacketProcessor.QUEUE_CAPACITY - 1) { assertTrue(enqueue()) }
            assertFalse(enqueue())
            runCurrent()
            assertEquals(PacketProcessor.QUEUE_CAPACITY - 1, observed)

            val remaining = PacketProcessor.MAX_PENDING_PAYLOAD_BYTES - hint.payload.size
            processor.processPacket(packet(0, ByteArray(remaining), "other-owner"))
            assertTrue(enqueue())
            assertFalse(enqueue())
            runCurrent()
            assertEquals(PacketProcessor.QUEUE_CAPACITY, observed)
            assertTrue(enqueue())
            processor.shutdown()
            assertFalse(enqueue())
            runCurrent()
            assertEquals(PacketProcessor.QUEUE_CAPACITY, observed)
        } finally {
            processor.shutdown()
        }
    }

    @Test
    fun `reassembled Noise still reaches handlers without borrowing the final fragment link`() = runTest {
        val processor = PacketProcessor("1111111111111111", StandardTestDispatcher(testScheduler))
        val proof = encryptedState()
        val handshake = proof.packet.copy(type = MessageType.NOISE_HANDSHAKE.value)
        val reassembled = listOf(proof.packet, handshake)
        val received = mutableListOf<RoutedPacket>()
        val base = mock<PacketProcessorDelegate>()
        processor.delegate = object : PacketProcessorDelegate by base {
            override fun getBroadcastRecipient() = ByteArray(8) { -1 }
            override fun validatePacketSecurity(packet: BitchatPacket, peerID: String) = true
            override fun handleFragment(packet: BitchatPacket) = reassembled[packet.payload.first().toInt()]
            override suspend fun handleNoiseEncrypted(routed: RoutedPacket) = received.add(routed)
            override suspend fun handleNoiseHandshake(routed: RoutedPacket) = received.add(routed)
        }
        try {
            for (index in reassembled.indices) {
                processor.processPacket(proof.copy(packet = proof.packet.copy(
                    type = MessageType.FRAGMENT.value, payload = byteArrayOf(index.toByte())
                )))
            }
            runCurrent()
            assertEquals(reassembled, received.map { it.packet })
            received.forEach {
                assertEquals(proof.peerID, it.peerID)
                assertEquals(proof.relayAddress, it.relayAddress)
                assertNull(it.ingressLinkID)
            }
        } finally {
            processor.shutdown()
        }
    }

    @Test
    fun `overload bounds queued packets and preserves accepted order`() = runTest {
        val handled = mutableListOf<ULong>()
        val delegate = recordingDelegate(handled)
        val processor = PacketProcessor("1111111111111111", StandardTestDispatcher(testScheduler))
        processor.delegate = delegate
        try {
            repeat(2_000) { processor.processPacket(packet(it)) }
            runCurrent()

            assertEquals((0 until PacketProcessor.QUEUE_CAPACITY).map { it.toULong() }, handled)
            processor.processPacket(packet(2_001))
            runCurrent()
            assertEquals(2_001uL, handled.last())
        } finally {
            processor.shutdown()
        }
    }

    @Test
    fun `global payload budget is released after processing and shutdown rejects ingress`() = runTest {
        val handled = mutableListOf<ULong>()
        val processor = PacketProcessor("1111111111111111", StandardTestDispatcher(testScheduler))
        processor.delegate = recordingDelegate(handled)
        try {
            val large = ByteArray(PacketProcessor.MAX_PENDING_PAYLOAD_BYTES / 2)
            repeat(4) { processor.processPacket(packet(it, large, "synthetic-peer-$it")) }
            runCurrent()
            assertEquals(listOf(0uL, 1uL), handled.sorted())

            processor.processPacket(packet(4, large))
            runCurrent()
            assertEquals(3, handled.size)
            processor.shutdown()
            processor.processPacket(packet(5))
            runCurrent()
            assertEquals(3, handled.size)
        } finally {
            processor.shutdown()
        }
    }

    @Test
    fun `one handler failure does not kill the queue or cause concurrent fallback`() = runTest {
        val handled = mutableListOf<ULong>()
        val processor = PacketProcessor("1111111111111111", StandardTestDispatcher(testScheduler))
        val delegate = recordingDelegate(handled)
        doAnswer { invocation ->
            val routed = invocation.getArgument<RoutedPacket>(0)
            if (routed.packet.timestamp == 0uL) error("synthetic handler failure")
            handled += routed.packet.timestamp
            Unit
        }.whenever(delegate).handleMessage(any())
        processor.delegate = delegate
        try {
            processor.processPacket(packet(0))
            processor.processPacket(packet(1))
            runCurrent()
            assertEquals(listOf(1uL), handled)
        } finally {
            processor.shutdown()
        }
    }

    @Test
    fun `suspended handler retains its payload budget and serializes subsequent packets`() = runTest {
        val handled = mutableListOf<ULong>()
        val gate = CompletableDeferred<Unit>()
        val base = recordingDelegate(handled)
        val processor = PacketProcessor("1111111111111111", StandardTestDispatcher(testScheduler))
        processor.delegate = object : PacketProcessorDelegate by base {
            override suspend fun handleMessage(routed: RoutedPacket) {
                if (routed.packet.timestamp == 0uL) gate.await()
                handled += routed.packet.timestamp
            }
        }
        try {
            val large = ByteArray(PacketProcessor.MAX_PENDING_PAYLOAD_BYTES / 2)
            processor.processPacket(packet(0, large))
            runCurrent()
            processor.processPacket(packet(1, large))
            processor.processPacket(packet(2, large, "synthetic-other-peer"))
            runCurrent()
            assertEquals(emptyList<ULong>(), handled)
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf(0uL, 1uL), handled)
            processor.processPacket(packet(3, large))
            runCurrent()
            assertEquals(listOf(0uL, 1uL, 3uL), handled)
        } finally {
            processor.shutdown()
        }
    }

    private suspend fun recordingDelegate(handled: MutableList<ULong>): PacketProcessorDelegate {
        val delegate = mock<PacketProcessorDelegate>()
        whenever(delegate.validatePacketSecurity(any(), any())).thenReturn(true)
        doAnswer { invocation ->
            handled += invocation.getArgument<RoutedPacket>(0).packet.timestamp
            Unit
        }.whenever(delegate).handleMessage(any())
        return delegate
    }

    private fun encryptedState() = RoutedPacket(
        BitchatPacket(
            type = MessageType.NOISE_ENCRYPTED.value,
            senderID = ByteArray(8) { 0x22 },
            recipientID = ByteArray(8) { 0x11 },
            timestamp = 0uL,
            payload = byteArrayOf(0x21),
            ttl = 0u
        ),
        peerID = "2222222222222222",
        relayAddress = "synthetic-address",
        ingressLinkID = "synthetic-link"
    )

    private fun hint() = BitchatPacket(
        type = MessageType.ANNOUNCE_V2.value,
        // Alias hashes to a different worker from the authenticated owner.
        senderID = ByteArray(8).apply { this[7] = 1 },
        timestamp = 0uL,
        payload = ByteArray(76),
        ttl = 1u
    )

    private fun packet(
        sequence: Int,
        payload: ByteArray = byteArrayOf(1),
        peerID: String = "2222222222222222",
    ) = RoutedPacket(
        BitchatPacket(
            type = MessageType.MESSAGE.value,
            senderID = ByteArray(8) { 2 },
            timestamp = sequence.toULong(),
            payload = payload,
            ttl = 0u,
        ),
        peerID = peerID,
    )
}
