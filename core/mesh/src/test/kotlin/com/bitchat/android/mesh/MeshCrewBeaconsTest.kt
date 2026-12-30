package com.bitchat.android.mesh

import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BinaryProtocol
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class MeshCrewBeaconsTest {
    private val heard = mutableListOf<HeardCrewBeacon>()
    private val payload = ByteArray(MeshCrewBeacons.PAYLOAD_BYTES) { it.toByte() }
        .also { it[0] = MeshCrewBeacons.VERSION }
    private var previousHandler: MeshGroupTrafficHandler? = null

    @Before
    fun setUp() {
        MeshCrewBeacons.reset()
        previousHandler = MeshGroupTraffic.handler
        val handler = mock<MeshGroupTrafficHandler>()
        doAnswer { heard += it.getArgument<HeardCrewBeacon>(0); Unit }.whenever(handler).onCrewBeacon(any())
        MeshGroupTraffic.handler = handler
    }

    @After
    fun tearDown() {
        MeshGroupTraffic.handler = previousHandler
        MeshCrewBeacons.reset()
    }

    /** A packet of somebody else. */
    private fun packet(
        sender: Int = 1,
        payload: ByteArray = this.payload,
        atMs: Long = NOW_MS,
        ttl: UByte = MeshCrewBeacons.ORIGIN_TTL
    ) = BitchatPacket(
        type = MessageType.CREW_BEACON.value,
        senderID = ByteArray(8) { sender.toByte() },
        timestamp = atMs.toULong(),
        payload = payload,
        ttl = ttl
    )

    @Test
    fun `a beacon survives the wire and says how far it came`() {
        val sent = MeshCrewBeacons.createPacket(payload, ByteArray(8) { 9 }, NOW_MS)
        val received = BinaryProtocol.decode(BinaryProtocol.encode(sent)!!)!!
        MeshCrewBeacons.reset()

        assertTrue(MeshCrewBeacons.receive(received.copy(ttl = 1u), NOW_MS + 100))

        assertArrayEquals(payload, heard.single().payload)
        assertEquals("0909090909090909", heard.single().senderID)
        assertEquals(1, heard.single().hops)
        assertEquals(NOW_MS + 100, heard.single().heardAtMs)
    }

    @Test
    fun `whatever does not look like a beacon goes nowhere`() {
        val bad = listOf(
            packet(payload = payload.copyOf(156)),
            packet(payload = payload + 0),
            packet(payload = payload.clone().also { it[0] = 2 }),
            packet(ttl = 3u),
            packet(atMs = NOW_MS - MeshCrewBeacons.MAX_AGE_MS - 1),
            packet(atMs = NOW_MS + MeshCrewBeacons.MAX_FUTURE_SKEW_MS + 1),
            packet().copy(timestamp = ULong.MAX_VALUE),
            packet().copy(recipientID = ByteArray(8) { 5 })
        )
        bad.forEach { assertFalse(MeshCrewBeacons.receive(it, NOW_MS)) }
        assertTrue(heard.isEmpty())
    }

    @Test
    fun `our own beacon is not heard again when a neighbour passes it on`() {
        val sent = MeshCrewBeacons.createPacket(payload, ByteArray(8) { 9 }, NOW_MS)
        assertFalse(MeshCrewBeacons.receive(sent.copy(ttl = 1u), NOW_MS + 300))
    }

    @Test
    fun `one sender and all together are held to a rate`() {
        assertTrue(MeshCrewBeacons.receive(packet(1), NOW_MS))
        assertFalse(MeshCrewBeacons.receive(packet(1), NOW_MS + MeshCrewBeacons.MIN_INTERVAL_MS - 1))
        assertTrue(MeshCrewBeacons.receive(packet(1), NOW_MS + MeshCrewBeacons.MIN_INTERVAL_MS))

        val accepted = (2..200).count { MeshCrewBeacons.receive(packet(it), NOW_MS + 10_000) }
        assertEquals(MeshCrewBeacons.MAX_PER_MINUTE - 2, accepted)
        assertTrue(MeshCrewBeacons.receive(packet(201), NOW_MS + 71_000))
    }

    @Test
    fun `a beacon is passed on, but proves nobody is there`() = runTest {
        val delegate = mock<PacketProcessorDelegate> {
            on { admit(any(), any()) } doReturn PacketAdmission.Accepted()
            on { getNetworkSize() } doReturn 1
            on { getBroadcastRecipient() } doReturn ByteArray(8) { 0xFF.toByte() }
        }
        val processor = PacketProcessor(
            "1111111111111111", StandardTestDispatcher(testScheduler), clockMs = { NOW_MS }
        )
        processor.delegate = delegate
        try {
            processor.processPacket(RoutedPacket(packet(), "2222222222222222", "link"))
            advanceUntilIdle()

            assertEquals(1, heard.size)
            val relayed = argumentCaptor<RoutedPacket>()
            verify(delegate).relayPacket(relayed.capture())
            assertEquals(MessageType.CREW_BEACON.value, relayed.firstValue.packet.type)
            verify(delegate, never()).updatePeerLastSeen(any())
        } finally {
            processor.shutdown()
        }
    }

    private companion object {
        const val NOW_MS = 1_700_000_000_000L
    }
}
