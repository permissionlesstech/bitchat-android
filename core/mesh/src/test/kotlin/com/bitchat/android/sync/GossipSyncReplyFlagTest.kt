package com.bitchat.android.sync

import com.bitchat.android.model.FragmentPayload
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.protocol.BinaryProtocol
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessagePadding
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GossipSyncReplyFlagTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val sent = mutableListOf<BitchatPacket>()
    private val boardNotice = BitchatPacket(
        type = MessageType.BOARD_POST.value,
        senderID = byteArrayOf(0x44, 0x44, 0x44, 0x44, 0x44, 0x44, 0x44, 0x44),
        timestamp = (NOW_MS - 5 * 24 * 60 * 60 * 1_000L).toULong(),
        payload = byteArrayOf(1),
        ttl = 7u
    )

    @Test
    fun `sync replies mark non-announcement packets and leave announcements unmarked`() {
        val manager = manager()
        val liveAnnounce = BitchatPacket(
            type = MessageType.ANNOUNCE.value,
            senderID = hex(LIVE_SENDER),
            timestamp = (NOW_MS - 150_000L).toULong(),
            payload = byteArrayOf(10),
            ttl = 7u
        )
        val departedAnnounce = BitchatPacket(
            type = MessageType.ANNOUNCE.value,
            senderID = hex(DEPARTED_SENDER),
            timestamp = (NOW_MS - 3 * 60 * 60 * 1_000L).toULong(),
            payload = byteArrayOf(11),
            ttl = 0u
        )
        val message = BitchatPacket(
            type = MessageType.MESSAGE.value,
            senderID = hex(DEPARTED_SENDER),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (NOW_MS - 3 * 60 * 60 * 1_000L + 1_000L).toULong(),
            payload = byteArrayOf(12),
            ttl = 7u
        )
        val groupMessagePayload = byteArrayOf(
            0x01, 0x00, 0x10, *ByteArray(16) { 0x01 },
            0x02, 0x00, 0x04, 0x00, 0x00, 0x00, 0x01,
            0x03, 0x00, 0x0C, *ByteArray(12) { 0x02 },
            0x04, 0x00, 0x11, *ByteArray(17) { 0x03 }
        )
        val groupMessage = BitchatPacket(
            type = MessageType.GROUP_MESSAGE.value,
            senderID = hex(LIVE_SENDER),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (NOW_MS - 3 * 60 * 60 * 1_000L + 2_000L).toULong(),
            payload = groupMessagePayload,
            ttl = 7u
        )
        val fileTransfer = BitchatPacket(
            type = MessageType.FILE_TRANSFER.value,
            senderID = hex(LIVE_SENDER),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (NOW_MS - 5 * 60 * 1_000L).toULong(),
            payload = byteArrayOf(13),
            ttl = 7u
        )
        val fileFragment = fragment(0x55, 1_000L, MessageType.FILE_TRANSFER, 14)
        val messageFragment = fragment(0x66, 2_000L, MessageType.MESSAGE, 15)
        val groupFragment = fragment(0x77, 3_000L, MessageType.GROUP_MESSAGE, 16)
        val announceFragment = fragment(0x88.toByte(), 4_000L, MessageType.ANNOUNCE, 17)

        listOf(
            liveAnnounce,
            departedAnnounce,
            message,
            groupMessage,
            fileTransfer,
            fileFragment,
            messageFragment,
            groupFragment,
            announceFragment
        ).forEach(manager::onPublicPacketSeen)

        manager.handleRequestSync(
            REQUESTER_ID,
            emptyRequest(GossipSyncManager.PRIMARY_SYNC_TYPES.union(SyncTypeFlags.BOARD))
        )
        manager.handleRequestSync(
            REQUESTER_ID,
            emptyRequest(SyncTypeFlags.FRAGMENTS_AND_FILES)
        )
        scope.advanceUntilIdle()

        assertEquals(10, sent.size)
        assertEquals(
            setOf(
                MessageType.ANNOUNCE.value,
                MessageType.MESSAGE.value,
                MessageType.GROUP_MESSAGE.value,
                MessageType.FILE_TRANSFER.value,
                MessageType.FRAGMENT.value,
                MessageType.BOARD_POST.value
            ),
            sent.map { it.type }.toSet()
        )
        assertEquals(2, sent.count { it.type == MessageType.ANNOUNCE.value })
        assertEquals(
            setOf(
                MessageType.FILE_TRANSFER.value,
                MessageType.MESSAGE.value,
                MessageType.GROUP_MESSAGE.value,
                MessageType.ANNOUNCE.value
            ),
            sent.filter { it.type == MessageType.FRAGMENT.value }
                .map { FragmentPayload.decode(it.payload)!!.originalType }
                .toSet()
        )

        sent.forEach { packet ->
            assertEquals("Expected TTL=0 for type ${packet.type}", 0, packet.ttl.toInt())
            val expectsSyncReply = when (packet.type) {
                MessageType.ANNOUNCE.value -> false
                MessageType.FRAGMENT.value ->
                    FragmentPayload.decode(packet.payload)!!.originalType != MessageType.ANNOUNCE.value
                else -> true
            }
            if (expectsSyncReply) {
                assertTrue("Expected isSyncReply=true for type ${packet.type}", packet.isSyncReply)
                assertTrue("Expected wire flag 0x10 for type ${packet.type}", packet.hasSyncReplyWireFlag())
            } else {
                assertFalse("Expected isSyncReply=false for type ${packet.type}", packet.isSyncReply)
                assertFalse("Expected wire flag 0x10 clear for type ${packet.type}", packet.hasSyncReplyWireFlag())
            }
        }
    }

    @Test
    fun `sync replies match canonical unpadded wire vectors`() {
        val manager = manager()
        val announce = BitchatPacket(
            type = MessageType.ANNOUNCE.value,
            senderID = hex(LIVE_SENDER),
            timestamp = (NOW_MS - 150_000L).toULong(),
            payload = hex("dead"),
            ttl = 7u
        )
        val message = BitchatPacket(
            type = MessageType.MESSAGE.value,
            senderID = hex(DEPARTED_SENDER),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (NOW_MS - 3 * 60 * 60 * 1_000L).toULong(),
            payload = hex("aabbcc"),
            ttl = 7u
        )

        manager.onPublicPacketSeen(announce)
        manager.onPublicPacketSeen(message)
        manager.handleRequestSync(REQUESTER_ID, emptyRequest(SyncTypeFlags.PUBLIC_MESSAGES))
        scope.advanceUntilIdle()

        val announceReply = sent.single { it.type == MessageType.ANNOUNCE.value }
        val messageReply = sent.single { it.type == MessageType.MESSAGE.value }

        val messageWire = requireNotNull(BinaryProtocol.encode(messageReply, padding = false))
        assertArrayEquals(
            hex("0102000000018bcf409c80110003333435363738393affffffffffffffffaabbcc"),
            messageWire
        )
        val decodedMessage = requireNotNull(BinaryProtocol.decode(messageWire))
        assertEquals(messageReply, decodedMessage)
        assertFalse(decodedMessage.isSyncReply)

        val signingPreimage = MessagePadding.unpad(requireNotNull(messageReply.toBinaryDataForSigning()))
        assertArrayEquals(
            hex("0102000000018bcf409c80010003333435363738393affffffffffffffffaabbcc"),
            signingPreimage
        )
        assertArrayEquals(message.toBinaryDataForSigning(), messageReply.toBinaryDataForSigning())

        val announceWire = requireNotNull(BinaryProtocol.encode(announceReply, padding = false))
        assertArrayEquals(
            hex("0101000000018bcfe31e100000022223242526272829dead"),
            announceWire
        )
        val decodedAnnounce = requireNotNull(BinaryProtocol.decode(announceWire))
        assertEquals(announceReply, decodedAnnounce)
        assertFalse(decodedAnnounce.isSyncReply)
    }

    private fun fragment(
        idByte: Byte,
        offsetMs: Long,
        originalType: MessageType,
        dataByte: Byte
    ) = BitchatPacket(
        type = MessageType.FRAGMENT.value,
        senderID = hex(LIVE_SENDER),
        recipientID = SpecialRecipients.BROADCAST,
        timestamp = (NOW_MS - 5 * 60 * 1_000L + offsetMs).toULong(),
        payload = FragmentPayload(
            fragmentID = ByteArray(FragmentPayload.FRAGMENT_ID_SIZE) { idByte },
            index = 0,
            total = 2,
            originalType = originalType.value,
            data = byteArrayOf(dataByte)
        ).encode(),
        ttl = 7u
    )

    private fun manager() = GossipSyncManager(
        myPeerID = MY_PEER_ID,
        scope = scope,
        configProvider = object : GossipSyncManager.ConfigProvider {
            override fun seenCapacity() = 100
            override fun gcsMaxBytes() = 400
            override fun gcsTargetFpr() = 0.0001
        },
        ioDispatcher = dispatcher,
        wallClockMs = { NOW_MS },
        boardPacketsProvider = { listOf(boardNotice) }
    ).also {
        it.delegate = object : GossipSyncManager.Delegate {
            override fun sendPacket(packet: BitchatPacket) = Unit
            override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) = Unit
            override suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket) { sent += packet }
            override fun signPacketForBroadcast(packet: BitchatPacket) = packet
        }
    }

    private fun emptyRequest(types: SyncTypeFlags) =
        RequestSyncPacket(p = 5, m = 1, data = ByteArray(0), types = types)

    private fun BitchatPacket.hasSyncReplyWireFlag(): Boolean {
        val encoded = requireNotNull(BinaryProtocol.encode(this)) {
            "Expected packet type $type to encode"
        }
        return (encoded[11].toInt() and 0x10) != 0
    }

    private fun hex(value: String): ByteArray = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private companion object {
        const val MY_PEER_ID = "0102030405060708"
        const val REQUESTER_ID = "1112131415161718"
        const val LIVE_SENDER = "2223242526272829"
        const val DEPARTED_SENDER = "333435363738393a"
        const val NOW_MS = 1_700_000_000_000L
    }
}
