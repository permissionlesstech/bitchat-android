package com.bitchat.android.sync

import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The archive replay path must mark what it serves as a solicited sync response.
 * BinaryProtocolTest covers the wire format; this pins the archive replay path for both
 * announcements and broadcast messages, where the flag could be dropped while the format
 * still supports it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GossipSyncRsrFlagTest {

    private val fixedNowMs = 1_700_000_000_000L
    private val broadcastSent = mutableListOf<BitchatPacket>()
    private val sent = mutableListOf<Pair<String, BitchatPacket>>()
    private lateinit var scope: TestScope
    private lateinit var manager: GossipSyncManager

    private val requester = "aabbccddeeff0011"

    private val delegate = object : GossipSyncManager.Delegate {
        override fun sendPacket(packet: BitchatPacket) {
            broadcastSent.add(packet)
        }
        override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) {
            sent.add(peerID to packet)
        }
        override fun signPacketForBroadcast(packet: BitchatPacket): BitchatPacket = packet
    }

    private val config = object : GossipSyncManager.ConfigProvider {
        override fun seenCapacity(): Int = 100
        override fun gcsMaxBytes(): Int = 400
        override fun gcsTargetFpr(): Double = 0.01
    }

    @Before
    fun setUp() {
        broadcastSent.clear()
        sent.clear()
        scope = TestScope()
        manager = GossipSyncManager(
            myPeerID = "1122334455667788",
            scope = scope,
            configProvider = config,
            ioDispatcher = StandardTestDispatcher(scope.testScheduler),
            monotonicClockMs = { scope.testScheduler.currentTime },
            wallClockMs = { fixedNowMs }
        )
        manager.delegate = delegate
    }

    @After
    fun tearDown() {
        manager.stop()
        scope.cancel()
    }

    private fun broadcastMessage(payload: String, ageMillis: Long): BitchatPacket = BitchatPacket(
        version = 1u,
        type = MessageType.MESSAGE.value,
        senderID = ByteArray(8) { 0x11 },
        recipientID = SpecialRecipients.BROADCAST,
        timestamp = (fixedNowMs - ageMillis).toULong(),
        payload = payload.toByteArray(),
        signature = ByteArray(64) { 0x22 },
        ttl = 7u
    )

    /** A filter the requester builds when it holds nothing: everything we have is missing. */
    private fun requestForNothingHeld() = RequestSyncPacket(p = 7, m = 1, data = ByteArray(0))

    @Test
    fun replayedMessagesAreMarkedAsSolicitedSyncResponses() {
        val original = broadcastMessage("history from an hour ago", ageMillis = 60 * 60 * 1000L)
        manager.onPublicPacketSeen(original)

        manager.handleRequestSync(requester, requestForNothingHeld())
        scope.advanceUntilIdle()

        assertEquals("one archived message should have been served", 1, sent.size)
        val (peer, served) = sent.single()
        assertEquals(requester, peer)
        assertTrue("a replayed packet must be marked as a sync response", served.isRSR)
        assertEquals("a sync response must not be relayed onward", 0u.toUByte(), served.ttl)
    }

    @Test
    fun replayPreservesTheOriginalTimestampAndPayload() {
        val original = broadcastMessage("unchanged", ageMillis = 3 * 60 * 60 * 1000L)
        manager.onPublicPacketSeen(original)

        manager.handleRequestSync(requester, requestForNothingHeld())
        scope.advanceUntilIdle()

        val served = sent.single().second
        assertEquals("timestamp must not be rewritten", original.timestamp, served.timestamp)
        assertTrue("payload must not be rewritten", served.payload.contentEquals(original.payload))
        assertTrue(
            "signature must be carried through unchanged",
            served.signature.contentEquals(original.signature)
        )
    }

    private fun announce(ageMillis: Long): BitchatPacket = BitchatPacket(
        version = 1u,
        type = MessageType.ANNOUNCE.value,
        senderID = ByteArray(8) { 0x33 },
        recipientID = null,
        timestamp = (fixedNowMs - ageMillis).toULong(),
        payload = "nickname".toByteArray(),
        signature = ByteArray(64) { 0x44 },
        ttl = 7u
    )

    /**
     * Archived announcements must be marked as sync responses just like broadcast messages,
     * pinning the unified replay loop against any future split that drops the flag for
     * announcements.
     */
    @Test
    fun replayedAnnouncesAreMarkedAsSolicitedSyncResponses() {
        manager.onPublicPacketSeen(announce(ageMillis = 150_000L))

        manager.handleRequestSync(requester, requestForNothingHeld())
        scope.advanceUntilIdle()

        assertEquals("the archived announce should have been served", 1, sent.size)
        val served = sent.single().second
        assertEquals(MessageType.ANNOUNCE.value, served.type)
        assertTrue("a replayed announce must be marked as a sync response", served.isRSR)
        assertEquals("a sync response must not be relayed onward", 0u.toUByte(), served.ttl)
    }

    @Test
    fun pacedResponseMarksAnnouncementsAndMessagesWithoutMutatingTheArchive() {
        val identity = announce(ageMillis = 1000L)
        val message = broadcastMessage("recent history", ageMillis = 500L)
            .copy(senderID = identity.senderID)
        manager.onPublicPacketSeen(identity)
        manager.onPublicPacketSeen(message)

        manager.handleRequestSync(requester, requestForNothingHeld())
        assertEquals("only the first response is submitted before the pacing delay", 1, sent.size)
        scope.advanceUntilIdle()

        assertEquals(listOf(MessageType.ANNOUNCE.value, MessageType.MESSAGE.value),
            sent.map { it.second.type })
        assertTrue(sent.all { it.first == requester && it.second.isRSR && it.second.ttl == 0u.toUByte() })
        assertTrue(scope.testScheduler.currentTime >= 20L)
        assertFalse(identity.isRSR)
        assertFalse(message.isRSR)
        assertEquals(identity.timestamp, sent[0].second.timestamp)
        assertEquals(message.timestamp, sent[1].second.timestamp)
    }

    @Test
    fun archivingDoesNotMarkThePacketWeStored() {
        // Serving marks the packet and storing must not. If archiving marked it, a packet would
        // be flagged on paths that are not sync responses.
        val original = broadcastMessage("stored", ageMillis = 1000L)
        manager.onPublicPacketSeen(original)

        assertFalse("the caller's packet must not be mutated", original.isRSR)
    }

    @Test
    fun outgoingRequestSyncPacketsAreNotMarkedAsRsr() {
        manager.start()
        scope.advanceTimeBy(GossipSyncManager.DEFAULT_SYNC_INTERVAL_MS)
        scope.runCurrent()
        manager.stop()

        assertEquals("one periodic sync request should have been sent", 1, broadcastSent.size)
        val request = broadcastSent.single()
        assertEquals(MessageType.REQUEST_SYNC.value, request.type)
        assertEquals(0u.toUByte(), request.ttl)
        assertFalse("outgoing REQUEST_SYNC must not carry the RSR flag", request.isRSR)
    }
}
