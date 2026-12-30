package com.bitchat.android.sync

import com.bitchat.android.model.FragmentPayload
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GossipSyncBoardTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val sent = mutableListOf<BitchatPacket>()
    private var notices = listOf(notice(1), notice(2))

    @Test
    fun `the board bit matches iOS`() {
        assertArrayEquals(byteArrayOf(0x00, 0x01), SyncTypeFlags.BOARD.encoded())
        assertEquals(SyncTypeFlags.BOARD, SyncTypeFlags.decode(byteArrayOf(0x00, 0x01)))
    }

    @Test
    fun `days-old notices are served as marked replies that travel one hop`() {
        manager().handleRequestSync(PEER_ID, emptyRequest(SyncTypeFlags.BOARD))
        scope.advanceUntilIdle()

        assertEquals(listOf(1, 2), sent.map { it.payload.single().toInt() })
        assertTrue(sent.all { it.isSyncReply && it.ttl == 0u.toUByte() })
    }

    @Test
    fun `peers that did not ask for notices get none`() {
        val manager = manager()
        manager.handleRequestSync(PEER_ID, emptyRequest(GossipSyncManager.PRIMARY_SYNC_TYPES))
        manager.handleRequestSync(PEER_ID, emptyRequest(null))
        scope.advanceUntilIdle()

        assertTrue(sent.isEmpty())
    }

    @Test
    fun `a request always reflects the notices held right now`() {
        val requester = manager()
        val responder = manager()
        fun missing(): List<Int> {
            sent.clear()
            val payload = requester.buildGcsPayload(SyncTypeFlags.BOARD)
            val held = notices
            notices = listOf(notice(1), notice(2), notice(3))
            responder.handleRequestSync(PEER_ID, RequestSyncPacket.decode(payload)!!)
            scope.advanceUntilIdle()
            notices = held
            return sent.map { it.payload.single().toInt() }
        }

        assertEquals(listOf(3), missing())
        notices = notices + notice(3)
        assertEquals(emptyList<Int>(), missing())
    }

    @Test
    fun `new neighbors and every round are asked for messages and notices at once`() {
        val manager = manager()
        manager.onPublicPacketSeen(message(1))
        manager.scheduleInitialSyncToPeer(PEER_ID, delayMs = 0)
        scope.runCurrent()

        val request = RequestSyncPacket.decode(sent.single().payload)!!
        assertEquals(GossipSyncManager.PRIMARY_SYNC_TYPES.union(SyncTypeFlags.BOARD), request.types)
        assertNull(request.sinceTimestamp)
        // Android up to 2.2.0 ignores the types and sends every message that the filter lacks.
        val filter = GCSFilter.decodeToSortedSet(request.p, request.m, request.data)
        assertTrue((notices + message(1)).all { packet ->
            GCSFilter.contains(filter, GCSFilter.h64(PacketIdUtil.computeIdBytes(packet)) % request.m)
        })

        sent.clear()
        manager.start()
        scope.advanceTimeBy(4 * INTERVAL_MS + 1)
        scope.runCurrent()
        assertEquals(4, sent.count { it.asksForNotices() })
        assertEquals(0, sent.count { it.requestedTypes() == SyncTypeFlags.BOARD })
        manager.stop()
    }

    @Test
    fun `notices that do not fit next to the messages get a request of their own`() {
        val manager = manager()
        repeat(99) { manager.onPublicPacketSeen(message(it)) }
        manager.scheduleInitialSyncToPeer(PEER_ID, delayMs = 0)
        scope.runCurrent()

        val requests = sent.map { RequestSyncPacket.decode(it.payload)!! }
        assertEquals(listOf(GossipSyncManager.PRIMARY_SYNC_TYPES, SyncTypeFlags.BOARD), requests.map { it.types })
        assertTrue("Neither cuts off old ones", requests.all { it.sinceTimestamp == null })

        sent.clear()
        manager.start()
        scope.advanceTimeBy(4 * INTERVAL_MS + 1)
        scope.runCurrent()
        assertEquals(4, sent.count { it.requestedTypes() == GossipSyncManager.PRIMARY_SYNC_TYPES })
        assertEquals(2, sent.count { it.requestedTypes() == SyncTypeFlags.BOARD })
        manager.stop()
    }

    @Test
    fun `a device that keeps no notices never asks for them`() {
        val manager = manager(keepsNotices = false)
        manager.scheduleInitialSyncToPeer(PEER_ID, delayMs = 0)
        manager.start()
        scope.advanceTimeBy(4 * INTERVAL_MS + 1)
        scope.runCurrent()

        assertTrue(sent.isNotEmpty())
        assertEquals(0, sent.count { it.asksForNotices() })
        manager.stop()
    }

    @Test
    fun `fragments of a packet that nobody needs later are dropped, and the others stay`() {
        val manager = manager()
        fun fragment(id: Int, index: Int) = BitchatPacket(
            type = MessageType.FRAGMENT.value,
            senderID = ByteArray(8) { 0x44 },
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (NOW_MS - 1_000 + index).toULong(),
            payload = FragmentPayload(
                ByteArray(8) { id.toByte() }, index, 3, MessageType.GROUP_MESSAGE.value, byteArrayOf(1)
            ).encode(),
            ttl = 7u
        )
        for (id in 1..2) for (index in 0..2) manager.onPublicPacketSeen(fragment(id, index))
        manager.removeFragmentsLike(fragment(1, 0))
        manager.handleRequestSync(PEER_ID, emptyRequest(SyncTypeFlags.FRAGMENTS_AND_FILES))
        scope.advanceUntilIdle()
        assertEquals(listOf(2, 2, 2), sent.map { it.payload.first().toInt() })
    }

    private fun manager(keepsNotices: Boolean = true) = GossipSyncManager(
        myPeerID = "0102030405060708",
        scope = scope,
        configProvider = object : GossipSyncManager.ConfigProvider {
            override fun seenCapacity() = 100
            override fun gcsMaxBytes() = 400
            override fun gcsTargetFpr() = 0.0001
        },
        syncIntervalProvider = { INTERVAL_MS },
        ioDispatcher = dispatcher,
        wallClockMs = { NOW_MS },
        boardPacketsProvider = if (keepsNotices) ({ notices }) else null
    ).also {
        it.delegate = object : GossipSyncManager.Delegate {
            override fun sendPacket(packet: BitchatPacket) { sent += packet }
            override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) { sent += packet }
            override fun signPacketForBroadcast(packet: BitchatPacket) = packet
        }
    }

    private fun BitchatPacket.requestedTypes(): SyncTypeFlags? = RequestSyncPacket.decode(payload)?.types

    private fun BitchatPacket.asksForNotices(): Boolean =
        requestedTypes()?.contains(MessageType.BOARD_POST) == true

    private fun emptyRequest(types: SyncTypeFlags?) =
        RequestSyncPacket(p = 5, m = 1, data = ByteArray(0), types = types)

    private fun notice(id: Int) = BitchatPacket(
        type = MessageType.BOARD_POST.value,
        senderID = ByteArray(8) { 0x22 },
        timestamp = (NOW_MS - 5 * 24 * 60 * 60 * 1000L + id).toULong(),
        payload = byteArrayOf(id.toByte()),
        ttl = 7u
    )

    private fun message(id: Int) = BitchatPacket(
        type = MessageType.MESSAGE.value,
        senderID = ByteArray(8) { 0x33 },
        timestamp = (NOW_MS - 1_000 + id).toULong(),
        payload = byteArrayOf(id.toByte()),
        ttl = 7u
    )

    private companion object {
        const val PEER_ID = "1112131415161718"
        const val NOW_MS = 1_700_000_000_000L
        const val INTERVAL_MS = 30_000L
    }
}
