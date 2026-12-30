package com.bitchat.android.sync

import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.protocol.WirePayload
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GossipSyncGroupTest {
    private val dispatcher = StandardTestDispatcher()

    @Test
    fun `typed group request serves only opaque group packets`() {
        val fixture = fixture()
        val publicPacket = packet(MessageType.MESSAGE, byteArrayOf(1))
        val groupPacket = packet(MessageType.GROUP_MESSAGE, byteArrayOf(2))
        fixture.manager.onPublicPacketSeen(publicPacket)
        fixture.manager.onPublicPacketSeen(groupPacket)

        fixture.manager.handleRequestSync(
            PEER_ID,
            RequestSyncPacket(
                p = 5,
                m = 1,
                data = ByteArray(0),
                types = SyncTypeFlags.GROUP_MESSAGE
            )
        )

        assertEquals(listOf(MessageType.GROUP_MESSAGE), fixture.delegate.sentTypes)
        fixture.scope.cancel()
    }

    @Test
    fun `initial request combines public and group sync bits`() {
        val fixture = fixture()
        fixture.manager.scheduleInitialSyncToPeer(PEER_ID, delayMs = 0)

        assertTrue(fixture.delegate.requestLatch.await(2, TimeUnit.SECONDS))
        val request = RequestSyncPacket.decode(fixture.delegate.lastRequestPayload!!)!!
        val types = requireNotNull(request.types)
        assertTrue(types.contains(MessageType.ANNOUNCE))
        assertTrue(types.contains(MessageType.MESSAGE))
        assertTrue(types.contains(MessageType.GROUP_MESSAGE))
        fixture.scope.cancel()
    }

    @Test
    fun `group messages outlive their sender's absence but not their departure`() {
        val fixture = fixture(dispatcher)
        fixture.manager.onPublicPacketSeen(packet(MessageType.GROUP_MESSAGE, byteArrayOf(1)))

        fixture.manager.removeAnnouncementForPeer(SENDER_ID)
        assertEquals(1, fixture.servedGroupMessages())

        fixture.manager.removeGroupMessagesFrom(SENDER_ID)
        assertEquals(0, fixture.servedGroupMessages())
        fixture.scope.cancel()
    }

    @Test
    fun `stored group messages are bounded by size`() {
        val fixture = fixture(dispatcher)
        repeat(50) { number ->
            fixture.manager.onPublicPacketSeen(
                packet(MessageType.GROUP_MESSAGE, ByteArray(100 * 1024) { number.toByte() })
            )
        }
        assertEquals(4 * 1024 / 100, fixture.servedGroupMessages())
        fixture.scope.cancel()
    }

    @Test
    fun `stored group messages count preserved compressed wire bytes against the size cap`() {
        val fixture = fixture(dispatcher)
        val compressedSize = 100 * 1024
        repeat(50) { number ->
            val payload = byteArrayOf(number.toByte())
            fixture.manager.onPublicPacketSeen(
                packet(
                    MessageType.GROUP_MESSAGE,
                    payload,
                    timestampMs = NOW_MS + number,
                    wirePayload = WirePayload(ByteArray(compressedSize), compressed = true, forPayload = payload)
                )
            )
        }
        assertEquals(GossipSyncManager.GROUP_MESSAGE_MAX_BYTES / (1 + compressedSize), fixture.servedGroupMessages())
        fixture.scope.cancel()
    }

    @Test
    fun `oversized group message does not evict existing stored packets`() {
        val fixture = fixture(dispatcher)
        fixture.manager.onPublicPacketSeen(packet(MessageType.GROUP_MESSAGE, byteArrayOf(1), NOW_MS))
        fixture.manager.onPublicPacketSeen(packet(MessageType.GROUP_MESSAGE, byteArrayOf(2), NOW_MS + 1))

        val tinyPayload = byteArrayOf(3)
        fixture.manager.onPublicPacketSeen(
            packet(
                MessageType.GROUP_MESSAGE,
                tinyPayload,
                timestampMs = NOW_MS + 2,
                wirePayload = WirePayload(
                    ByteArray(GossipSyncManager.GROUP_MESSAGE_MAX_BYTES),
                    compressed = true,
                    forPayload = tinyPayload
                )
            )
        )
        fixture.manager.onPublicPacketSeen(
            packet(
                MessageType.GROUP_MESSAGE,
                ByteArray(GossipSyncManager.GROUP_MESSAGE_MAX_BYTES + 1) { 4 },
                NOW_MS + 3
            )
        )
        assertEquals(2, fixture.servedGroupMessages())
        fixture.scope.cancel()
    }

    @Test
    fun `group messages older than six hours or from the future are not stored`() {
        val fixture = fixture(dispatcher)
        val sixHoursMs = 6 * 60 * 60 * 1000L
        fixture.manager.onPublicPacketSeen(
            packet(MessageType.GROUP_MESSAGE, byteArrayOf(1), NOW_MS - sixHoursMs - 1)
        )
        fixture.manager.onPublicPacketSeen(
            packet(MessageType.GROUP_MESSAGE, byteArrayOf(2), NOW_MS + 120_001)
        )
        assertEquals(0, fixture.servedGroupMessages())
        fixture.scope.cancel()
    }

    @Test
    fun `group messages age out after six hours`() {
        val fixture = fixture(dispatcher)
        fixture.manager.onPublicPacketSeen(packet(MessageType.GROUP_MESSAGE, byteArrayOf(1)))
        fixture.manager.onPublicPacketSeen(
            packet(MessageType.GROUP_MESSAGE, byteArrayOf(2), NOW_MS + 60_000)
        )
        assertEquals(2, fixture.servedGroupMessages())

        fixture.clock.nowMs += 6 * 60 * 60 * 1000L + 1
        assertEquals("The cached window expires with its oldest entry", 1, fixture.servedGroupMessages())
        fixture.clock.nowMs += 60_000
        assertEquals(0, fixture.servedGroupMessages())
        fixture.scope.cancel()
    }

    private fun Fixture.servedGroupMessages(): Int {
        delegate.sentTypes.clear()
        manager.handleRequestSync(
            PEER_ID,
            RequestSyncPacket(
                p = 5, m = 1, data = ByteArray(0), types = SyncTypeFlags.GROUP_MESSAGE
            )
        )
        // Replies are paced, so let the virtual clock run until all are sent.
        dispatcher.scheduler.advanceUntilIdle()
        return delegate.sentTypes.size
    }

    private fun fixture(dispatcher: CoroutineDispatcher = Dispatchers.Default): Fixture {
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val clock = Clock()
        val manager = GossipSyncManager(
            myPeerID = MY_ID,
            scope = scope,
            configProvider = object : GossipSyncManager.ConfigProvider {
                override fun seenCapacity() = 100
                override fun gcsMaxBytes() = 400
                override fun gcsTargetFpr() = 0.01
            },
            wallClockMs = { clock.nowMs }
        )
        val delegate = RecordingSyncDelegate()
        manager.delegate = delegate
        return Fixture(scope, manager, delegate, clock)
    }

    private fun packet(
        type: MessageType,
        payload: ByteArray,
        timestampMs: Long = NOW_MS,
        wirePayload: WirePayload? = null
    ) =
        BitchatPacket(
            type = type.value,
            senderID = ByteArray(8) { 0x11 },
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = timestampMs.toULong(),
            payload = payload,
            ttl = 1u,
            wirePayload = wirePayload
        )

    private data class Fixture(
        val scope: CoroutineScope,
        val manager: GossipSyncManager,
        val delegate: RecordingSyncDelegate,
        val clock: Clock
    )

    private class Clock {
        @Volatile
        var nowMs = NOW_MS
    }

    companion object {
        private const val MY_ID = "0011223344556677"
        private const val SENDER_ID = "1111111111111111"
        private const val PEER_ID = "8899aabbccddeeff"
        private const val NOW_MS = 1_700_000_000_000L
    }
}

private class RecordingSyncDelegate : GossipSyncManager.Delegate {
    val sentTypes = mutableListOf<MessageType>()
    val requestLatch = CountDownLatch(1)
    @Volatile
    var lastRequestPayload: ByteArray? = null

    override fun sendPacket(packet: BitchatPacket) {
        record(packet)
    }

    override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) {
        record(packet)
    }

    override fun signPacketForBroadcast(packet: BitchatPacket) = packet

    private fun record(packet: BitchatPacket) {
        val type = MessageType.fromValue(packet.type) ?: return
        if (type == MessageType.REQUEST_SYNC) {
            lastRequestPayload = packet.payload
            requestLatch.countDown()
        } else {
            sentTypes += type
        }
    }
}
