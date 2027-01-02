package com.bitchat.android.board

import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.mesh.FragmentManager
import com.bitchat.android.mesh.PacketProcessor
import com.bitchat.android.mesh.PacketProcessorDelegate
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BinaryProtocol
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.protocol.WirePayload
import com.bitchat.android.util.AppConstants
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.File
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class MeshBoardTrafficTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = TestScope()
    private val author = TestAuthor(1)
    private val store by lazy { BoardStore(File(folder.root, "notices.bin"), { NOW_MS }, scope.backgroundScope) }

    @Before
    fun keepNotices() {
        MeshBoardTraffic.store = store
    }

    @After
    fun forgetStore() {
        MeshBoardTraffic.store = null
    }

    @Test
    fun `valid notices are kept and relayed, forged and directed ones are not`() {
        val post = author.post(1)
        val forged = author.post(2).run {
            BoardPost(
                postID, geohash, "Changed", authorSigningKey, authorNickname, createdAtMs, expiresAtMs, flags, signature
            )
        }

        assertTrue(MeshBoardTraffic.receive(post.toPacket(), NOW_MS))
        assertTrue(MeshBoardTraffic.receive(author.post(3).toPacket().copy(recipientID = SpecialRecipients.BROADCAST), NOW_MS))
        assertFalse(MeshBoardTraffic.receive(forged.toPacket(), NOW_MS))
        assertFalse(MeshBoardTraffic.receive(author.post(4).toPacket().copy(recipientID = ByteArray(8) { 1 }), NOW_MS))
        assertFalse(MeshBoardTraffic.receive(post.toPacket().copy(payload = byteArrayOf(1)), NOW_MS))

        assertEquals(listOf("Notice 1", "Notice 3"), store.posts.value.map { it.content })
    }

    @Test
    fun `a device without a store relays live notices only`() {
        MeshBoardTraffic.store = null

        assertTrue(MeshBoardTraffic.receive(author.post(1).toPacket(), NOW_MS))
        assertTrue(MeshBoardTraffic.receive(author.tombstone(1).toPacket(), NOW_MS))
        assertFalse(MeshBoardTraffic.receive(author.post(1).toPacket(), NOW_MS + DAY_MS))
    }

    @Test
    fun `a tombstone with an oversized compressed wire payload is neither kept nor relayed`() {
        val tombstone = author.tombstone(1)
        val bloated = tombstone.toPacket().copy(
            wirePayload = WirePayload(ByteArray(BoardWire.MAX_PAYLOAD_BYTES + 1), true, tombstone.encode())
        )

        assertFalse(MeshBoardTraffic.receive(bloated, NOW_MS))
        assertTrue(store.syncCandidates().isEmpty())

        MeshBoardTraffic.store = null
        assertFalse(MeshBoardTraffic.receive(bloated, NOW_MS))
    }

    @Test
    fun `a notice does not make the one who sent it look present`() = runTest {
        val relayed = mutableListOf<BitchatPacket>()
        val delegate = mock<PacketProcessorDelegate>()
        whenever(delegate.validatePacketSecurity(any(), any())).thenReturn(true)
        whenever(delegate.getNetworkSize()).thenReturn(2)
        whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        doAnswer { relayed += it.getArgument<RoutedPacket>(0).packet; Unit }
            .whenever(delegate).relayPacket(any())
        val processor = PacketProcessor(
            "1111111111111111", StandardTestDispatcher(testScheduler), clockMs = { NOW_MS }
        )
        processor.delegate = delegate
        try {
            processor.processPacket(RoutedPacket(author.post(1).toPacket(), "2222222222222222", "link"))
            advanceUntilIdle()

            assertEquals(1, store.posts.value.size)
            assertEquals(listOf(MessageType.BOARD_POST.value), relayed.map { it.type })
            verify(delegate, never()).updatePeerLastSeen(any())
        } finally {
            processor.shutdown()
        }
    }

    @Test
    fun `a long notice can be replayed in fragments until it expires`() {
        val random = Random(1)
        val content = String(CharArray(512) { 'a' + random.nextInt(26) }) // does not compress well
        val post = author.post(1, content = content, expiresAtMs = NOW_MS + 7 * DAY_MS)
        val replayed = post.toPacket().copy(ttl = AppConstants.SYNC_TTL_HOPS, isSyncReply = true)
        val fragments = FragmentManager().createFragments(replayed)

        assertTrue(fragments.size > 1)
        assertTrue("iOS drops old fragments that are not marked", fragments.all { it.isMarkedOnWire() })
        assertTrue(fragments.all { BroadcastPacketPolicy.isFreshBroadcast(it, NOW_MS + 7 * DAY_MS) })
        assertFalse(fragments.any { BroadcastPacketPolicy.isFreshBroadcast(it, NOW_MS + 8 * DAY_MS) })
    }

    @Test
    fun `fragments of other packets still go stale after fifteen minutes`() {
        val message = BitchatPacket(
            type = MessageType.MESSAGE.value,
            senderID = ByteArray(8) { 0x22 },
            timestamp = NOW_MS.toULong(),
            payload = ByteArray(2_000) { (it * 31).toByte() },
            ttl = 7u
        )
        val fragments = FragmentManager().createFragments(message)

        assertTrue(fragments.size > 1)
        assertFalse(fragments.any { it.isMarkedOnWire() })
        assertFalse(fragments.any { BroadcastPacketPolicy.isFreshBroadcast(it, NOW_MS + 16 * 60_000) })
    }

    @Test
    fun `the sync reply mark is not signed and changes nothing for the receiver`() {
        val packet = author.post(1).toPacket()
        val marked = packet.copy(isSyncReply = true)

        assertTrue(packet.toBinaryDataForSigning().contentEquals(marked.toBinaryDataForSigning()))
        assertEquals(packet, BinaryProtocol.decode(marked.toBinaryData()!!))
    }

    private fun BitchatPacket.isMarkedOnWire(): Boolean {
        val flags = toBinaryData()!![11].toInt()
        return flags and BinaryProtocol.Flags.IS_SYNC_REPLY.toInt() != 0
    }
}
