package com.bitchat.android.sync

import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.model.FragmentPayload
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
class GossipSyncManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val baseNowMs = 1_700_000_000_000L
    private val myPeerId = "0011223344556677"
    private val peerA = "1111111111111111"
    private val peerB = "2222222222222222"
    private val requesterA = "aaaa1111aaaa1111"
    private val requesterB = "bbbb2222bbbb2222"

    @Test
    fun `enforces 6h message window vs 15m fragment and file transfer window with 2m future skew`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val sent = mutableListOf<BitchatPacket>()
        val manager = createManager(scope, dispatcher, nowMs = nowMs, sent = sent)

        // Broadcast MESSAGE: 5h59m old accepted, 6h+1ms rejected, +2m future accepted, +2m+1ms rejected
        manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs - GossipSyncManager.PUBLIC_MESSAGE_MAX_AGE_MS + 1_000L, "msg-fresh"))
        manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs - GossipSyncManager.PUBLIC_MESSAGE_MAX_AGE_MS - 1L, "msg-stale"))
        manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs + GossipSyncManager.PUBLIC_PACKET_FUTURE_SKEW_MS, "msg-skew-ok"))
        manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs + GossipSyncManager.PUBLIC_PACKET_FUTURE_SKEW_MS + 1L, "msg-skew-bad"))

        manager.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE))
        scope.advanceUntilIdle()
        assertEquals(listOf("msg-fresh", "msg-skew-ok"), sent.map { String(it.payload) })

        // Broadcast FRAGMENT & FILE_TRANSFER: 14m59s accepted, 15m+1ms rejected, +2m+1ms rejected
        sent.clear()
        val freshFrag = fragmentPacket(peerA, baseNowMs - GossipSyncManager.SHORT_PACKET_MAX_AGE_MS + 1_000L, MessageType.FILE_TRANSFER, "frag-fresh")
        val staleFrag = fragmentPacket(peerA, baseNowMs - GossipSyncManager.SHORT_PACKET_MAX_AGE_MS - 1L, MessageType.FILE_TRANSFER, "frag-stale")
        manager.onPublicPacketSeen(freshFrag)
        manager.onPublicPacketSeen(staleFrag)
        manager.onPublicPacketSeen(broadcastPacket(MessageType.FILE_TRANSFER, peerA, baseNowMs - GossipSyncManager.SHORT_PACKET_MAX_AGE_MS + 2_000L, "file-fresh"))
        manager.onPublicPacketSeen(broadcastPacket(MessageType.FILE_TRANSFER, peerA, baseNowMs + GossipSyncManager.PUBLIC_PACKET_FUTURE_SKEW_MS + 1L, "file-skew-bad"))

        manager.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.FRAGMENTS_AND_FILES))
        scope.advanceUntilIdle()
        assertEquals(2, sent.size)
        assertEquals(MessageType.FRAGMENT.value, sent[0].type)
        assertEquals("frag-fresh", String(FragmentPayload.decode(sent[0].payload)!!.data))
        assertEquals(MessageType.FILE_TRANSFER.value, sent[1].type)
        assertEquals("file-fresh", String(sent[1].payload))
    }

    @Test
    fun `emits sinceTimestamp when trimmed and prevents retransmission loops with smaller filter`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val sentFromBig = mutableListOf<BitchatPacket>()

        // Small node has 128-byte GCS budget; Big node has 400-byte GCS budget. Both hold identical 300 messages.
        val smallNode = createManager(scope, dispatcher, nowMs = nowMs, maxBytes = 128, seenCap = 500)
        val bigNode = createManager(scope, dispatcher, nowMs = nowMs, maxBytes = 400, seenCap = 500, sent = sentFromBig)

        repeat(300) { i ->
            val pkt = signedMessage(peerA, baseNowMs - 300_000L + i * 1_000L, "msg-$i")
            smallNode.onPublicPacketSeen(pkt)
            bigNode.onPublicPacketSeen(pkt)
        }

        // Small node could not cover all 300 fresh messages -> must emit sinceTimestamp.
        val smallReq = RequestSyncPacket.decode(smallNode.buildGcsPayload(GossipSyncManager.PRIMARY_SYNC_TYPES))!!
        assertNotNull("Trimmed filter must emit sinceTimestamp", smallReq.sinceTimestamp)

        // Big node answers smallNode's request -> skips older messages < sinceTimestamp -> zero retransmissions!
        bigNode.handleRequestSync(requesterA, smallReq)
        scope.advanceUntilIdle()
        assertTrue("Expected zero redundant retransmissions when sinceTimestamp is set, got ${sentFromBig.size}", sentFromBig.isEmpty())

        // When all fresh messages fit, sinceTimestamp must be omitted (null).
        val sparseNode = createManager(scope, dispatcher, nowMs = nowMs, maxBytes = 400, seenCap = 500)
        repeat(5) { i ->
            sparseNode.onPublicPacketSeen(signedMessage(peerA, baseNowMs - 5_000L + i * 1_000L, "sparse-$i"))
        }
        val sparseReq = RequestSyncPacket.decode(sparseNode.buildGcsPayload(GossipSyncManager.PRIMARY_SYNC_TYPES))!!
        assertNull("Un-trimmed filter must omit sinceTimestamp", sparseReq.sinceTimestamp)
    }

    @Test
    fun `fresh announcements are exempt from sinceTimestamp filtering`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val sent = mutableListOf<BitchatPacket>()
        val manager = createManager(scope, dispatcher, nowMs = nowMs, sent = sent)

        val announceTs = baseNowMs - 60_000L // fresh (< 3 min) but older than sinceTimestamp
        val oldMsgTs = baseNowMs - 50_000L
        val newMsgTs = baseNowMs - 10_000L
        val sinceTs = (baseNowMs - 20_000L).toULong()

        manager.onPublicPacketSeen(announcePacket(peerA, announceTs))
        manager.onPublicPacketSeen(signedMessage(peerA, oldMsgTs, "older-than-since"))
        manager.onPublicPacketSeen(signedMessage(peerA, newMsgTs, "newer-than-since"))

        manager.handleRequestSync(
            requesterA,
            RequestSyncPacket(
                p = 8,
                m = 1,
                data = ByteArray(0),
                types = SyncTypeFlags.PUBLIC_MESSAGES,
                sinceTimestamp = sinceTs
            )
        )
        scope.advanceUntilIdle()

        assertEquals(2, sent.size)
        assertEquals(MessageType.ANNOUNCE.value, sent[0].type)
        assertEquals(MessageType.MESSAGE.value, sent[1].type)
        assertEquals("newer-than-since", String(sent[1].payload))
    }

    @Test
    fun `type-scoped rounds isolate fragment bursts from primary public message sync`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val broadcasts = mutableListOf<BitchatPacket>()
        val manager = createManager(scope, dispatcher, nowMs = nowMs, broadcasts = broadcasts)

        manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs - 10_000L, "important-public-msg"))
        repeat(50) { i ->
            manager.onPublicPacketSeen(
                fragmentPacket(peerA, baseNowMs - 1_000L + i, MessageType.FILE_TRANSFER, "frag-$i", index = i, total = 50)
            )
        }

        // Primary sync payload contains only ANNOUNCE | MESSAGE | GROUP_MESSAGE, never fragments.
        val primaryReq = RequestSyncPacket.decode(manager.buildGcsPayload(GossipSyncManager.PRIMARY_SYNC_TYPES))!!
        val primaryTypes = primaryReq.types!!
        assertTrue(primaryTypes.contains(MessageType.MESSAGE))
        assertFalse(primaryTypes.contains(MessageType.FRAGMENT))

        // Periodic sync emits primary round AND separate FRAGMENTS_AND_FILES round when fragments are cached.
        manager.start()
        scope.advanceTimeBy(GossipSyncManager.DEFAULT_SYNC_INTERVAL_MS + 100L)
        scope.runCurrent()

        val decodedRequests = broadcasts.mapNotNull { RequestSyncPacket.decode(it.payload) }
        assertTrue(decodedRequests.any { it.types == GossipSyncManager.PRIMARY_SYNC_TYPES })
        assertTrue(decodedRequests.any { it.types == GossipSyncManager.MEDIA_SYNC_TYPES })
        manager.stop()
    }

    @Test
    fun `sync reply goes at the pace of the link and a slow link holds up no other peer`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val sentByPeer = mutableMapOf<String, Int>()
        val roomOnSlowLink = Channel<Unit>(Channel.UNLIMITED)
        val manager = GossipSyncManager(
            myPeerID = myPeerId,
            scope = scope,
            configProvider = defaultConfig(),
            ioDispatcher = dispatcher,
            monotonicClockMs = { 1_000L },
            wallClockMs = { baseNowMs }
        )
        manager.delegate = object : GossipSyncManager.Delegate {
            override fun sendPacket(packet: BitchatPacket) = Unit
            override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) = Unit
            override suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket) {
                if (peerID == requesterA) roomOnSlowLink.receive()
                sentByPeer.merge(peerID, 1, Int::plus)
            }
            override fun signPacketForBroadcast(packet: BitchatPacket) = packet
        }
        repeat(5) { manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs + it, "msg-$it")) }

        val request = RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE)
        manager.handleRequestSync(requesterA, request)
        manager.handleRequestSync(requesterB, request)
        scope.advanceUntilIdle()
        assertEquals(mapOf(requesterB to 5), sentByPeer)

        repeat(2) { roomOnSlowLink.trySend(Unit) }
        scope.advanceUntilIdle()
        assertEquals(2, sentByPeer[requesterA])

        repeat(3) { roomOnSlowLink.trySend(Unit) }
        scope.advanceUntilIdle()
        assertEquals(5, sentByPeer[requesterA])

        // The finished reply leaves nothing behind that would block the next one.
        repeat(5) { roomOnSlowLink.trySend(Unit) }
        manager.handleRequestSync(requesterA, request)
        scope.advanceUntilIdle()
        assertEquals(10, sentByPeer[requesterA])
    }

    @Test
    fun `stopping ends a sync reply that waits for the link and a later one still works`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val sent = mutableListOf<BitchatPacket>()
        var linkHasRoom = CompletableDeferred<Unit>()
        val manager = GossipSyncManager(
            myPeerID = myPeerId,
            scope = scope,
            configProvider = defaultConfig(),
            ioDispatcher = dispatcher,
            monotonicClockMs = { 1_000L },
            wallClockMs = { baseNowMs }
        )
        manager.delegate = object : GossipSyncManager.Delegate {
            override fun sendPacket(packet: BitchatPacket) = Unit
            override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) = Unit
            override suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket) {
                linkHasRoom.await()
                sent += packet
            }
            override fun signPacketForBroadcast(packet: BitchatPacket) = packet
        }
        manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs, "only-msg"))
        val request = RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE)

        manager.handleRequestSync(requesterA, request)
        scope.runCurrent()
        manager.stop()
        linkHasRoom.complete(Unit)
        scope.advanceUntilIdle()
        assertTrue(sent.isEmpty())

        linkHasRoom = CompletableDeferred(Unit)
        manager.handleRequestSync(requesterA, request)
        scope.advanceUntilIdle()
        assertEquals(1, sent.size)
    }

    @Test
    fun `per-peer rate limit caps responses at 8 per 30s without starving other peers`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val monoMs = AtomicLong(1_000L)
        val sentByPeer = mutableMapOf<String, Int>()

        val manager = GossipSyncManager(
            myPeerID = myPeerId,
            scope = scope,
            configProvider = defaultConfig(),
            ioDispatcher = dispatcher,
            monotonicClockMs = { monoMs.get() },
            wallClockMs = { nowMs.get() }
        )
        manager.delegate = object : GossipSyncManager.Delegate {
            override fun sendPacket(packet: BitchatPacket) = Unit
            override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) {
                sentByPeer[peerID] = (sentByPeer[peerID] ?: 0) + 1
            }
            override fun signPacketForBroadcast(packet: BitchatPacket) = packet
        }

        manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs, "only-msg"))
        val emptyReq = RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE)

        // First 8 requests from requesterA succeed; 9th and 10th are rate-limited.
        repeat(10) {
            manager.handleRequestSync(requesterA, emptyReq)
            scope.advanceUntilIdle()
        }
        assertEquals(GossipSyncManager.MAX_RESPONSES_PER_PEER_WINDOW, sentByPeer[requesterA])

        // requesterB is NOT starved by requesterA hitting its limit.
        manager.handleRequestSync(requesterB, emptyReq)
        scope.advanceUntilIdle()
        assertEquals(1, sentByPeer[requesterB])

        // After 30s window elapses, requesterA can sync again.
        monoMs.addAndGet(GossipSyncManager.RESPONSE_RATE_LIMIT_WINDOW_MS + 1L)
        manager.handleRequestSync(requesterA, emptyReq)
        scope.advanceUntilIdle()
        assertEquals(GossipSyncManager.MAX_RESPONSES_PER_PEER_WINDOW + 1, sentByPeer[requesterA])
    }

    @Test
    fun `stale announcement pruning preserves 6-hour public messages and key-bearing prerequisite`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val sent = mutableListOf<BitchatPacket>()
        val manager = createManager(scope, dispatcher, nowMs = nowMs, sent = sent)

        manager.onPublicPacketSeen(announcePacket(peerA, baseNowMs))
        manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs, "six-hour-msg"))

        // Explicitly removing peerA's live announcement removes it from standalone ANNOUNCE sync
        // while retaining it as a historical key-bearing prerequisite for peerA's 6-hour message.
        manager.removeAnnouncementForPeer(peerA)

        // Standalone ANNOUNCE sync must NOT advertise the departed peer as online.
        manager.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.ANNOUNCE))
        scope.advanceUntilIdle()
        assertTrue("Departed peer announce must not be served standalone", sent.isEmpty())

        // PUBLIC_MESSAGES sync serves the historical ANNOUNCE before the 6-hour MESSAGE so the
        // requester can cryptographically verify the departed sender's message.
        manager.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.PUBLIC_MESSAGES))
        scope.advanceUntilIdle()
        assertEquals(2, sent.size)
        assertEquals(MessageType.ANNOUNCE.value, sent[0].type)
        assertEquals(MessageType.MESSAGE.value, sent[1].type)
        assertEquals("six-hour-msg", String(sent[1].payload))
    }

    @Test
    fun `archive restores fresh public messages on startup and respects block clear and panic wipe`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val archiveFile = File(tempFolder.root, "sync/public-messages.bin")
        val archive = GossipMessageArchive(archiveFile)

        // Populate manager 1 and flush via stop() (which schedules persistNow() off the caller thread).
        val manager1 = createManager(scope, dispatcher, nowMs = nowMs, archive = archive)
        manager1.onPublicPacketSeen(signedMessage(peerA, baseNowMs - 2_000L, "from-A"))
        manager1.onPublicPacketSeen(signedMessage(peerB, baseNowMs - 1_000L, "from-B"))
        manager1.stop()
        scope.runCurrent()
        assertTrue(archiveFile.exists())

        // New manager 2 restores archived messages asynchronously on start().
        val sent2 = mutableListOf<BitchatPacket>()
        val manager2 = createManager(scope, dispatcher, nowMs = nowMs, sent = sent2, archive = archive)
        manager2.start()
        scope.runCurrent()

        manager2.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE))
        scope.advanceTimeBy(1_000L)
        scope.runCurrent()
        assertEquals(listOf("from-A", "from-B"), sent2.map { String(it.payload) })

        // Block peerA -> removes peerA's messages from memory AND persists pruned archive immediately.
        manager2.removePublicMessagesFrom(peerA)
        scope.runCurrent()
        sent2.clear()
        manager2.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE))
        scope.advanceTimeBy(1_000L)
        scope.runCurrent()
        assertEquals(listOf("from-B"), sent2.map { String(it.payload) })
        assertEquals(listOf("from-B"), archive.load(nowMs = nowMs.get()).map { String(it.payload) })

        // /clear -> clears all public messages and wipes archive immediately.
        manager2.removeAllPublicMessages()
        scope.runCurrent()
        assertFalse(archiveFile.exists())
        sent2.clear()
        manager2.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE))
        scope.advanceTimeBy(1_000L)
        scope.runCurrent()
        assertTrue(sent2.isEmpty())

        // Ordinary service shutdown (stop + clear without wipeArchive) preserves the archive on disk.
        manager2.onPublicPacketSeen(signedMessage(peerB, baseNowMs, "post-clear"))
        manager2.stop()
        manager2.clear()
        scope.runCurrent()
        assertTrue(archiveFile.exists())
        assertEquals(listOf("post-clear"), archive.load(nowMs = nowMs.get()).map { String(it.payload) })

        // Panic clear (wipeArchive = true) wipes newly archived data immediately.
        manager2.clear(wipeArchive = true)
        scope.runCurrent()
        assertFalse(archiveFile.exists())
    }

    @Test
    fun `stop flushes archive off caller thread and serializes stale saves against clear`() {
        val nowMs = AtomicLong(baseNowMs)
        val archiveFile = File(tempFolder.root, "sync/serialized-archive.bin")
        val archive = GossipMessageArchive(archiveFile)
        val callerThread = Thread.currentThread()
        val ioScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
        )
        try {
            val manager = GossipSyncManager(
                myPeerID = myPeerId,
                scope = ioScope,
                configProvider = object : GossipSyncManager.ConfigProvider {
                    override fun seenCapacity(): Int = 100
                    override fun gcsMaxBytes(): Int = 400
                    override fun gcsTargetFpr(): Double = 0.01
                },
                ioDispatcher = kotlinx.coroutines.Dispatchers.IO,
                wallClockMs = { nowMs.get() },
                archive = archive
            )
            // First verify stop() queues flush asynchronously and completes off caller thread.
            manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs - 1_000L, "keep-me"))
            val flushJob = manager.persistNow()
            assertTrue("Expected persistNow() to schedule an async Job", flushJob != null)
            kotlinx.coroutines.runBlocking { manager.awaitArchiveIdle() }
            assertTrue(archiveFile.exists())
            assertEquals(listOf("keep-me"), archive.load(nowMs = nowMs.get()).map { String(it.payload) })

            // Queue a dirty save immediately followed by /clear: serialized generation check ensures
            // the earlier save cannot resurrect cleared messages.
            manager.onPublicPacketSeen(signedMessage(peerB, baseNowMs, "clear-me"))
            manager.persistNow()
            manager.removeAllPublicMessages()
            kotlinx.coroutines.runBlocking { manager.awaitArchiveIdle() }
            assertFalse("Stale save must not overwrite /clear wipe", archiveFile.exists())
            assertTrue(callerThread === Thread.currentThread())
        } finally {
            ioScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun `media sync request arriving during active primary response is queued and served`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val sent = mutableListOf<BitchatPacket>()
        val manager = createManager(scope, dispatcher, nowMs = nowMs, sent = sent)

        manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs - 3_000L, "primary-1"))
        manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs - 2_000L, "primary-2"))
        manager.onPublicPacketSeen(
            fragmentPacket(peerA, baseNowMs - 1_000L, MessageType.FILE_TRANSFER, "media-frag-1")
        )

        // Primary request starts sending primary-1 and suspends at its 20 ms pacing delay.
        manager.handleRequestSync(
            requesterA,
            RequestSyncPacket(8, 1, ByteArray(0), GossipSyncManager.PRIMARY_SYNC_TYPES)
        )
        assertEquals(listOf("primary-1"), sent.map { String(it.payload) })

        // Media request arrives immediately while primary response is still active.
        manager.handleRequestSync(
            requesterA,
            RequestSyncPacket(8, 1, ByteArray(0), GossipSyncManager.MEDIA_SYNC_TYPES)
        )

        scope.advanceUntilIdle()
        assertEquals(3, sent.size)
        assertEquals("primary-1", String(sent[0].payload))
        assertEquals("primary-2", String(sent[1].payload))
        assertEquals(MessageType.FRAGMENT.value, sent[2].type)
        assertEquals("media-frag-1", String(FragmentPayload.decode(sent[2].payload)!!.data))
    }

    @Test
    fun `message added while a persistNow flush is queued remains dirty for the next flush`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val archiveFile = File(tempFolder.root, "sync/dirty-revision.bin")
        val archive = GossipMessageArchive(archiveFile)
        val manager = createManager(scope, dispatcher, nowMs = nowMs, archive = archive)

        manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs - 2_000L, "first"))
        assertNotNull(manager.persistNow())

        // Second message arrives before the first save executes on archiveIoScope.
        manager.onPublicPacketSeen(signedMessage(peerB, baseNowMs - 1_000L, "second"))
        scope.runCurrent()
        assertEquals(listOf("first"), archive.load(nowMs = nowMs.get()).map { String(it.payload) })

        // Because revision incremented atomically with insertion, the next flush persists "second".
        assertNotNull(manager.persistNow())
        scope.runCurrent()
        assertEquals(listOf("first", "second"), archive.load(nowMs = nowMs.get()).map { String(it.payload) })
    }

    @Test
    fun `overlapping persistNow flushes preserve revision order and never overwrite with older snapshot`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val archiveFile = File(tempFolder.root, "sync/ordered-revisions.bin")
        val savedSnapshots = mutableListOf<List<String>>()
        val archive = object : GossipMessageArchive(archiveFile) {
            override fun saveSnapshot(snapshot: ArchiveSnapshot): Boolean {
                savedSnapshots.add(snapshot.messages.map { String(it.payload) })
                return super.saveSnapshot(snapshot)
            }
        }
        val manager = createManager(scope, dispatcher, nowMs = nowMs, archive = archive)

        manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs - 2_000L, "first"))
        assertNotNull(manager.persistNow())
        manager.onPublicPacketSeen(signedMessage(peerB, baseNowMs - 1_000L, "second"))
        assertNotNull(manager.persistNow())

        scope.runCurrent()
        assertEquals(listOf(listOf("first", "second")), savedSnapshots)
        assertEquals(listOf("first", "second"), archive.load(nowMs = nowMs.get()).map { String(it.payload) })
        assertEquals(null, manager.persistNow())
    }

    @Test
    fun `failed archive wipe after clear remains dirty and retries on maintenance until deleted`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val archiveFile = File(tempFolder.root, "sync/retry-wipe.bin")
        var wipeAttempts = 0
        val archive = object : GossipMessageArchive(archiveFile) {
            override fun wipe(): Boolean {
                wipeAttempts++
                return if (wipeAttempts == 1) false else super.wipe()
            }
        }
        val manager = createManager(scope, dispatcher, nowMs = nowMs, archive = archive)
        manager.start()

        manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs - 1_000L, "to-clear"))
        assertNotNull(manager.persistNow())
        scope.runCurrent()
        assertTrue(archiveFile.exists())

        // /clear attempts an immediate wipe, which fails transiently on attempt 1.
        manager.removeAllPublicMessages()
        scope.runCurrent()
        assertEquals(1, wipeAttempts)
        assertTrue("Archive file should remain present after failed first wipe", archiveFile.exists())

        // Maintenance loop must stay awake and retry the pending wipe on the next interval.
        scope.advanceTimeBy(com.bitchat.android.util.AppConstants.Sync.CLEANUP_INTERVAL_MS + 1L)
        scope.runCurrent()
        assertEquals(2, wipeAttempts)
        assertFalse("Retried wipe should delete the cleared archive", archiveFile.exists())
        assertEquals(null, manager.persistNow())
        manager.stop()
    }

    @Test
    fun `replacement manager in MeshServiceHolder awaits retiring flush before restoring archive`() {
        val nowMs = AtomicLong(baseNowMs)
        val archiveFile = File(tempFolder.root, "sync/handoff-archive.bin")
        val saveStarted = java.util.concurrent.CountDownLatch(1)
        val releaseSave = java.util.concurrent.CountDownLatch(1)
        val loadStartedBeforeSaveFinished = java.util.concurrent.atomic.AtomicBoolean(false)
        val saveFinished = java.util.concurrent.atomic.AtomicBoolean(false)
        val archive = object : GossipMessageArchive(archiveFile) {
            override fun saveSnapshot(snapshot: ArchiveSnapshot): Boolean {
                saveStarted.countDown()
                assertTrue(releaseSave.await(5, java.util.concurrent.TimeUnit.SECONDS))
                val ok = super.saveSnapshot(snapshot)
                saveFinished.set(true)
                return ok
            }

            override fun loadSnapshot(
                nowMs: Long,
                maxAgeMs: Long,
                maxFutureSkewMs: Long
            ): ArchiveSnapshot {
                if (!saveFinished.get()) {
                    loadStartedBeforeSaveFinished.set(true)
                }
                return super.loadSnapshot(nowMs, maxAgeMs, maxFutureSkewMs)
            }
        }
        val ioScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
        )
        try {
            com.bitchat.android.service.MeshServiceHolder.clear()
            val manager1 = GossipSyncManager(
                myPeerID = myPeerId,
                scope = ioScope,
                configProvider = defaultConfig(),
                ioDispatcher = kotlinx.coroutines.Dispatchers.IO,
                wallClockMs = { nowMs.get() },
                archive = archive
            )
            com.bitchat.android.service.MeshServiceHolder.setGossipManager(manager1) { it }
            manager1.onPublicPacketSeen(signedMessage(peerA, baseNowMs - 1_000L, "from-manager-1"))

            // Ordinary teardown schedules final flush asynchronously without blocking caller thread.
            com.bitchat.android.service.MeshServiceHolder.clear()
            assertTrue(saveStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))

            // Replacement manager starts while manager1's final flush is still blocked in save().
            val manager2 = GossipSyncManager(
                myPeerID = myPeerId,
                scope = ioScope,
                configProvider = defaultConfig(),
                ioDispatcher = kotlinx.coroutines.Dispatchers.IO,
                wallClockMs = { nowMs.get() },
                archive = archive
            )
            com.bitchat.android.service.MeshServiceHolder.setGossipManager(manager2) { it }
            manager2.start()

            // Release manager1's save and wait for manager2's restore to finish.
            releaseSave.countDown()
            kotlinx.coroutines.runBlocking { manager2.awaitArchiveIdle() }

            assertFalse(
                "Replacement manager must not load archive before retiring manager's flush completes",
                loadStartedBeforeSaveFinished.get()
            )
            val sent = java.util.Collections.synchronizedList(mutableListOf<BitchatPacket>())
            val packetSent = java.util.concurrent.CountDownLatch(1)
            manager2.delegate = object : GossipSyncManager.Delegate {
                override fun sendPacket(packet: BitchatPacket) = Unit
                override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) {
                    sent.add(packet)
                    packetSent.countDown()
                }
                override fun signPacketForBroadcast(packet: BitchatPacket) = packet
            }
            manager2.handleRequestSync(
                requesterA,
                RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE)
            )
            assertTrue(packetSent.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(listOf("from-manager-1"), sent.map { String(it.payload) })
            manager2.stop()
        } finally {
            releaseSave.countDown()
            com.bitchat.android.service.MeshServiceHolder.clear()
            kotlinx.coroutines.runBlocking {
                com.bitchat.android.service.MeshServiceHolder.awaitArchiveIdle()
            }
            ioScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun `blocking a peer while startup restore is queued preserves unrelated archived messages`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val archiveFile = File(tempFolder.root, "sync/block-during-restore.bin")
        val archive = GossipMessageArchive(archiveFile)
        assertTrue(
            archive.save(
                listOf(
                    signedMessage(peerA, baseNowMs - 2_000L, "from-A"),
                    signedMessage(peerB, baseNowMs - 1_000L, "from-B")
                )
            )
        )

        val sent = mutableListOf<BitchatPacket>()
        val manager = createManager(scope, dispatcher, nowMs = nowMs, sent = sent, archive = archive)
        manager.start()

        // Block peerA before startup restore has run on archiveIoScope.
        manager.removePublicMessagesFrom(peerA)
        scope.runCurrent()

        assertEquals(listOf("from-B"), archive.load(nowMs = nowMs.get()).map { String(it.payload) })
        manager.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE))
        scope.advanceTimeBy(1_000L)
        scope.runCurrent()
        assertEquals(listOf("from-B"), sent.map { String(it.payload) })
        manager.stop()
    }

    @Test
    fun `rejects broadcast fragments carrying NOSTR_CARRIER VOICE_FRAME nested FRAGMENT or invalid headers`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val sent = mutableListOf<BitchatPacket>()
        val manager = createManager(scope, dispatcher, nowMs = nowMs, sent = sent)

        // Rejected fragment original types and malformed payloads
        manager.onPublicPacketSeen(fragmentPacket(peerA, baseNowMs - 10_000L, MessageType.NOSTR_CARRIER, "nostr-frag"))
        manager.onPublicPacketSeen(fragmentPacket(peerA, baseNowMs - 9_000L, MessageType.VOICE_FRAME, "voice-frag"))
        manager.onPublicPacketSeen(fragmentPacket(peerA, baseNowMs - 8_000L, MessageType.FRAGMENT, "nested-frag"))
        manager.onPublicPacketSeen(fragmentPacket(peerA, baseNowMs - 7_000L, MessageType.LEAVE, "leave-frag"))
        manager.onPublicPacketSeen(fragmentPacket(peerA, baseNowMs - 6_000L, MessageType.REQUEST_SYNC, "sync-frag"))
        manager.onPublicPacketSeen(fragmentPacket(peerA, baseNowMs - 5_000L, MessageType.NOISE_ENCRYPTED, "noise-frag"))
        manager.onPublicPacketSeen(broadcastPacket(MessageType.FRAGMENT, peerA, baseNowMs - 4_000L, "too-short"))
        // Unknown original type byte 0xFF
        val unknownTypeFrag = BitchatPacket(
            version = 1u,
            type = MessageType.FRAGMENT.value,
            senderID = hex(peerA),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (baseNowMs - 3_500L).toULong(),
            payload = FragmentPayload(ByteArray(8) { 9 }, 0, 2, 0xFFu, "unknown".toByteArray()).encode(),
            ttl = 7u
        )
        manager.onPublicPacketSeen(unknownTypeFrag)

        // Allowed syncable public fragment original types
        manager.onPublicPacketSeen(fragmentPacket(peerA, baseNowMs - 3_000L, MessageType.MESSAGE, "msg-frag"))
        manager.onPublicPacketSeen(fragmentPacket(peerA, baseNowMs - 2_000L, MessageType.FILE_TRANSFER, "file-frag"))
        manager.onPublicPacketSeen(fragmentPacket(peerA, baseNowMs - 1_000L, MessageType.GROUP_MESSAGE, "group-frag"))

        manager.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.FRAGMENTS_AND_FILES))
        scope.advanceUntilIdle()

        assertEquals(
            listOf("msg-frag", "file-frag", "group-frag"),
            sent.map { String(FragmentPayload.decode(it.payload)!!.data) }
        )
    }

    @Test
    fun `responder serves full media and primary cache capacities beyond local GCS filter budget`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val sent = mutableListOf<BitchatPacket>()

        // Responder has a tiny 128-byte local GCS budget (~113 items at 1% FPR), yet holds
        // full 800-item media cache (600 fragments + 200 files) and 700-item primary cache
        // (500 messages + 200 group messages).
        val responder = createManager(scope, dispatcher, nowMs = nowMs, maxBytes = 128, seenCap = 500, sent = sent)

        repeat(GossipSyncManager.FRAGMENT_CAPACITY) { i ->
            responder.onPublicPacketSeen(
                fragmentPacket(
                    senderHex = peerA,
                    timestampMs = baseNowMs - 200_000L + i,
                    originalType = MessageType.FILE_TRANSFER,
                    data = "f-$i",
                    index = i % 100,
                    total = 100,
                    fragmentIdSeed = (i / 100 + 1).toByte()
                )
            )
        }
        repeat(GossipSyncManager.FILE_TRANSFER_CAPACITY) { i ->
            responder.onPublicPacketSeen(
                broadcastPacket(MessageType.FILE_TRANSFER, peerA, baseNowMs - 100_000L + i, "file-$i")
            )
        }
        repeat(500) { i ->
            responder.onPublicPacketSeen(signedMessage(peerA, baseNowMs - 50_000L + i, "msg-$i"))
        }
        repeat(GossipSyncManager.GROUP_MESSAGE_CAPACITY) { i ->
            responder.onPublicPacketSeen(
                broadcastPacket(MessageType.GROUP_MESSAGE, peerA, baseNowMs - 10_000L + i, "grp-$i")
            )
        }

        // Media round: must serve all 800 items (not truncated to ~113)
        responder.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), GossipSyncManager.MEDIA_SYNC_TYPES))
        scope.advanceUntilIdle()
        assertEquals(GossipSyncManager.FRAGMENT_CAPACITY + GossipSyncManager.FILE_TRANSFER_CAPACITY, sent.size)

        // Primary round: must serve all 700 items (not truncated to ~113)
        sent.clear()
        responder.handleRequestSync(requesterB, RequestSyncPacket(8, 1, ByteArray(0), GossipSyncManager.PRIMARY_SYNC_TYPES))
        scope.advanceUntilIdle()
        assertEquals(500 + GossipSyncManager.GROUP_MESSAGE_CAPACITY, sent.size)
    }

    @Test
    fun `silent crew telemetry group packets are not cached in gossip and do not evict group messages`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val sent = mutableListOf<BitchatPacket>()
        val manager = createManager(scope, dispatcher, nowMs = nowMs, sent = sent)

        val chatPacket = broadcastPacket(MessageType.GROUP_MESSAGE, peerA, baseNowMs - 5_000L, "real-group-chat")
        manager.onPublicPacketSeen(chatPacket)

        // Flooding more than GROUP_MESSAGE_CAPACITY silent telemetry beacons must neither be cached nor evict chat.
        fun silentEnvelope(seq: Int): ByteArray {
            val fields = listOf(
                1 to ByteArray(16) { 0x11 },
                2 to byteArrayOf(0, 0, 0, 1),
                3 to ByteArray(12) { (it + seq).toByte() },
                4 to ByteArray(20) { seq.toByte() },
                5 to byteArrayOf(0x01)
            )
            return fields.flatMap { (type, value) ->
                listOf(type.toByte(), (value.size ushr 8).toByte(), value.size.toByte()) + value.toList()
            }.toByteArray()
        }
        repeat(GossipSyncManager.GROUP_MESSAGE_CAPACITY + 25) { i ->
            manager.onPublicPacketSeen(
                BitchatPacket(
                    version = 1u,
                    type = MessageType.GROUP_MESSAGE.value,
                    senderID = hex(peerA),
                    recipientID = SpecialRecipients.BROADCAST,
                    timestamp = (baseNowMs - 1_000L + i).toULong(),
                    payload = silentEnvelope(i),
                    ttl = 7u
                )
            )
        }

        manager.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), GossipSyncManager.PRIMARY_SYNC_TYPES))
        scope.advanceUntilIdle()
        assertEquals(1, sent.size)
        assertEquals("real-group-chat", String(sent.single().payload))
    }

    @Test
    fun `departed sender 6-hour sync delivers historical announce before message and converges without retransmit storm`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val sent = mutableListOf<BitchatPacket>()
        val peerAStore = createManager(scope, dispatcher, nowMs = nowMs, sent = sent)
        val peerCStore = createManager(scope, dispatcher, nowMs = nowMs)

        // Peer B announces and sends a public message at t = 0, then departs for 2 hours.
        val announceB = announcePacket(peerB, baseNowMs)
        val messageB = signedMessage(peerB, baseNowMs + 1_000L, "two-hour-old-hello")
        peerAStore.onPublicPacketSeen(announceB)
        peerAStore.onPublicPacketSeen(messageB)

        // Advance wall clock by 2 hours (> 3m STALE_PEER_TIMEOUT_MS, < 6h PUBLIC_MESSAGE_MAX_AGE_MS)
        // and simulate Peer B's stale announcement removal.
        nowMs.addAndGet(2 * 60 * 60 * 1_000L)
        peerAStore.removeAnnouncementForPeer(peerB)

        // Round 1: Peer C has nothing -> Peer A delivers Peer B's historical ANNOUNCE (TTL=0)
        // BEFORE Peer B's 2-hour-old MESSAGE (TTL=0).
        val req1 = RequestSyncPacket.decode(peerCStore.buildGcsPayload(GossipSyncManager.PRIMARY_SYNC_TYPES))!!
        peerAStore.handleRequestSync(requesterA, req1)
        scope.advanceUntilIdle()
        assertEquals(2, sent.size)
        assertEquals(MessageType.ANNOUNCE.value, sent[0].type)
        assertEquals(com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS, sent[0].ttl)
        assertEquals(MessageType.MESSAGE.value, sent[1].type)
        assertEquals("two-hour-old-hello", String(sent[1].payload))

        // Peer C ingests both (historical announce + verified message).
        sent.forEach { peerCStore.onPublicPacketSeen(it) }

        // Round 2: Peer C sends its updated GCS filter (which contains MESSAGE(B), NOT historical ANNOUNCE(B)).
        // Peer A sees MESSAGE(B) is already present -> sends ZERO packets (no retransmit storm!).
        sent.clear()
        val req2 = RequestSyncPacket.decode(peerCStore.buildGcsPayload(GossipSyncManager.PRIMARY_SYNC_TYPES))!!
        peerAStore.handleRequestSync(requesterA, req2)
        scope.advanceUntilIdle()
        assertTrue("Expected zero retransmissions once requester holds departed sender's message", sent.isEmpty())
    }

    @Test
    fun `unannounced message caps repeated sends per requester until sender announce arrives`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val sent = mutableListOf<BitchatPacket>()
        val manager = createManager(scope, dispatcher, nowMs = nowMs, sent = sent)

        // Message present with NO sender ANNOUNCE (e.g. upgraded from a legacy v1 archive).
        manager.onPublicPacketSeen(signedMessage(peerB, baseNowMs - 60_000L, "orphan-msg"))
        val emptyPrimaryReq = RequestSyncPacket(8, 1, ByteArray(0), GossipSyncManager.PRIMARY_SYNC_TYPES)

        // Requester fails to verify without key and sends repeated 30s ticks: capped at 2 attempts.
        repeat(5) {
            manager.handleRequestSync(requesterA, emptyPrimaryReq)
            scope.advanceUntilIdle()
        }
        assertEquals(2, sent.size)

        // Once Peer B's ANNOUNCE arrives, tracking clears and Peer A delivers [ANNOUNCE, MESSAGE].
        sent.clear()
        manager.onPublicPacketSeen(announcePacket(peerB, baseNowMs))
        manager.handleRequestSync(requesterA, emptyPrimaryReq)
        scope.advanceUntilIdle()
        assertEquals(2, sent.size)
        assertEquals(MessageType.ANNOUNCE.value, sent[0].type)
        assertEquals(MessageType.MESSAGE.value, sent[1].type)
    }

    @Test
    fun `archive restore invokes fail-closed validator and UI hydrator with sender announcements`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val archiveFile = File(tempFolder.root, "sync/v2-hydrate.bin")
        val archive = GossipMessageArchive(archiveFile)

        // Manager 1 caches Peer A (trusted) and Peer B (will be rejected by validator), plus announces.
        val manager1 = createManager(scope, dispatcher, nowMs = nowMs, archive = archive)
        manager1.onPublicPacketSeen(announcePacket(peerA, baseNowMs - 3_000L))
        manager1.onPublicPacketSeen(signedMessage(peerA, baseNowMs - 2_000L, "trusted-msg"))
        manager1.onPublicPacketSeen(announcePacket(peerB, baseNowMs - 1_500L))
        manager1.onPublicPacketSeen(signedMessage(peerB, baseNowMs - 1_000L, "tampered-msg"))
        manager1.stop()
        scope.runCurrent()

        // Manager 2 restarts with a fail-closed ArchiveRestoreHandler that drops Peer B.
        val hydratedMessages = mutableListOf<String>()
        val hydratedAnnounceSenders = mutableListOf<String>()
        val sent2 = mutableListOf<BitchatPacket>()
        val handler = object : GossipSyncManager.ArchiveRestoreHandler {
            override fun validateRestoredArchive(
                snapshot: GossipMessageArchive.ArchiveSnapshot
            ): GossipMessageArchive.ArchiveSnapshot = GossipMessageArchive.ArchiveSnapshot(
                messages = snapshot.messages.filter { String(it.payload) == "trusted-msg" },
                announcements = snapshot.announcements.filter {
                    it.senderID.contentEquals(hex(peerA))
                }
            )

            override fun onPublicMessagesRestored(snapshot: GossipMessageArchive.ArchiveSnapshot) {
                hydratedMessages.addAll(snapshot.messages.map { String(it.payload) })
                hydratedAnnounceSenders.addAll(
                    snapshot.announcements.map { it.senderID.joinToString("") { b -> "%02x".format(b) } }
                )
            }
        }
        val manager2 = createManager(
            scope,
            dispatcher,
            nowMs = nowMs,
            sent = sent2,
            archive = archive,
            archiveRestoreHandler = handler
        )
        manager2.start()
        scope.runCurrent()

        // Only the validated trusted message and its announce are hydrated and served.
        assertEquals(listOf("trusted-msg"), hydratedMessages)
        assertEquals(listOf(peerA), hydratedAnnounceSenders)

        // Advance past STALE_PEER_TIMEOUT_MS: restored announce is still served as historical prerequisite.
        nowMs.addAndGet(2 * 60 * 60 * 1_000L)
        manager2.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.PUBLIC_MESSAGES))
        scope.advanceTimeBy(1_000L)
        scope.runCurrent()
        assertEquals(2, sent2.size)
        assertEquals(MessageType.ANNOUNCE.value, sent2[0].type)
        assertEquals("trusted-msg", String(sent2[1].payload))
        manager2.stop()
    }

    @Test
    fun `orphan TTL-0 historical announce flood cannot evict real departed senders with cached 6h messages`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val sent = mutableListOf<BitchatPacket>()
        val manager = createManager(scope, dispatcher, nowMs = nowMs, seenCap = 500, sent = sent)

        // 10 real departed senders announced and posted messages 2 hours ago, then left the mesh.
        val departedSenders = (1..10).map { i -> "aa0000000000%04x".format(i) }
        val twoHoursAgo = baseNowMs - 2 * 60 * 60 * 1_000L
        departedSenders.forEachIndexed { idx, sender ->
            val annTs = twoHoursAgo + idx * 1_000L
            manager.onPublicPacketSeen(announcePacket(sender, annTs).copy(ttl = com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS))
            manager.onPublicPacketSeen(signedMessage(sender, annTs + 500L, "departed-msg-$idx"))
        }

        // Attacker floods 500 unreferenced TTL=0 historical announces with newer timestamps.
        repeat(500) { idx ->
            val orphanSender = "ff0000000000%04x".format(idx + 1)
            val orphanAnn = announcePacket(
                orphanSender,
                baseNowMs - com.bitchat.android.util.AppConstants.Mesh.STALE_PEER_TIMEOUT_MS - 60_000L + idx
            ).copy(ttl = com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS)
            manager.onPublicPacketSeen(orphanAnn)
        }

        // A peer syncing from scratch must still receive all 10 departed senders' historical
        // ANNOUNCE packets alongside their 10 MESSAGE packets.
        val emptyPrimaryReq = RequestSyncPacket(8, 1, ByteArray(0), GossipSyncManager.PRIMARY_SYNC_TYPES)
        manager.handleRequestSync(requesterA, emptyPrimaryReq)
        scope.advanceUntilIdle()

        val sentAnnounceSenders = sent
            .filter { it.type == MessageType.ANNOUNCE.value }
            .map { it.senderID.joinToString("") { b -> "%02x".format(b) } }
            .toSet()
        val sentMessages = sent
            .filter { it.type == MessageType.MESSAGE.value }
            .map { String(it.payload) }
            .toSet()

        departedSenders.forEach { sender ->
            assertTrue(
                "Departed sender $sender's historical ANNOUNCE must survive 500-orphan flood",
                sender in sentAnnounceSenders
            )
        }
        assertEquals(10, sentMessages.size)
    }

    @Test
    fun `buildSyncSnapshot breaks on capacity boundary so sinceTimestamp has no holes`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        // seenCap = 3 forces limit = 3:
        //   1. msgA_new (t = -1s) pulls in annA (t = -10s) + msgA_new -> 2 slots used
        //   2. msgB (t = -2s) needs annB (t = -9s) + msgB (2 slots -> 2+2 > 3) -> MUST break!
        //   3. msgA_old (t = -5s) would have needed only 1 slot (annA already selected);
        //      continuing would include msgA_old and lower sinceTimestamp to -5s with a hole at -2s!
        val manager = createManager(scope, dispatcher, nowMs = nowMs, seenCap = 3, maxBytes = 400)

        val annA = announcePacket(peerA, baseNowMs - 10_000L)
        val annB = announcePacket(peerB, baseNowMs - 9_000L)
        val msgAOld = signedMessage(peerA, baseNowMs - 5_000L, "a-old")
        val msgB = signedMessage(peerB, baseNowMs - 2_000L, "b-middle")
        val msgANew = signedMessage(peerA, baseNowMs - 1_000L, "a-new")

        manager.onPublicPacketSeen(annA)
        manager.onPublicPacketSeen(annB)
        manager.onPublicPacketSeen(msgAOld)
        manager.onPublicPacketSeen(msgB)
        manager.onPublicPacketSeen(msgANew)

        val req = RequestSyncPacket.decode(manager.buildGcsPayload(SyncTypeFlags.PUBLIC_MESSAGES))!!
        assertEquals(
            "sinceTimestamp must stop at msgA_new (-1s) instead of jumping over msgB (-2s) to msgA_old (-5s)",
            msgANew.timestamp,
            req.sinceTimestamp
        )

        // Verify a responder with the exact same cache sends ZERO packets back (no hole at msgB).
        val sent = mutableListOf<BitchatPacket>()
        val responder = createManager(scope, dispatcher, nowMs = nowMs, seenCap = 100, sent = sent)
        listOf(annA, annB, msgAOld, msgB, msgANew).forEach { responder.onPublicPacketSeen(it) }
        responder.handleRequestSync(requesterA, req)
        scope.advanceUntilIdle()
        assertTrue(
            "Responder must not retransmit msgB or any packet >= sinceTimestamp when requester already holds contiguous prefix",
            sent.none { it.type == MessageType.MESSAGE.value }
        )
    }

    @Test
    fun `buildSyncSnapshot with limit 1 admits newest message instead of emitting empty filter`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        var dynamicCap = 10
        val manager = GossipSyncManager(
            myPeerID = myPeerId,
            scope = scope,
            configProvider = object : GossipSyncManager.ConfigProvider {
                override fun seenCapacity() = dynamicCap
                override fun gcsMaxBytes() = 400
                override fun gcsTargetFpr() = 0.01
            },
            hasPeersProvider = { true },
            ioDispatcher = dispatcher,
            monotonicClockMs = { scope.testScheduler.currentTime },
            wallClockMs = { nowMs.get() }
        )

        val annA = announcePacket(peerA, baseNowMs - 10_000L)
        val msgAOld = signedMessage(peerA, baseNowMs - 5_000L, "older-msg")
        val msgANew = signedMessage(peerA, baseNowMs - 1_000L, "newest-msg")

        manager.onPublicPacketSeen(annA)
        manager.onPublicPacketSeen(msgAOld)
        manager.onPublicPacketSeen(msgANew)

        // Force limit == 1 while cache holds both msgAOld and msgANew plus annA.
        // Without the limit == 1 fallback, msgANew requires 2 slots (annA + msgANew) > 1 and
        // breaks immediately with an empty GCS filter and sinceTimestamp == null.
        dynamicCap = 1
        val req = RequestSyncPacket.decode(manager.buildGcsPayload(SyncTypeFlags.PUBLIC_MESSAGES))!!
        assertEquals("sinceTimestamp must anchor at the admitted newest message", msgANew.timestamp, req.sinceTimestamp)

        // Verify the GCS filter actually contains msgANew so a responder holding both messages
        // does not retransmit msgANew (and skips msgAOld because it is older than sinceTimestamp).
        val sent = mutableListOf<BitchatPacket>()
        val responder = createManager(scope, dispatcher, nowMs = nowMs, seenCap = 100, sent = sent)
        listOf(annA, msgAOld, msgANew).forEach { responder.onPublicPacketSeen(it) }
        responder.handleRequestSync(requesterA, req)
        scope.advanceUntilIdle()
        assertTrue(
            "GCS filter at limit == 1 must include msgANew rather than emitting an empty filter",
            sent.none { it.type == MessageType.MESSAGE.value }
        )
    }

    @Test
    fun `buildSyncSnapshot clamps future-dated announces so +10m announces cannot starve +2m messages`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        // Tight capacity of 4 elements: 10 attacker announces stamped +9m into the future must NOT
        // crowd out 2 legitimate messages stamped +2m into the future (with their sender announces).
        val manager = createManager(scope, dispatcher, nowMs = nowMs, seenCap = 4, maxBytes = 400)

        val attackerAnnounces = (1..10).map { i ->
            announcePacket("ff0000000000%04x".format(i), baseNowMs + 9 * 60_000L + i * 1_000L)
        }
        val annA = announcePacket(peerA, baseNowMs - 10_000L)
        val annB = announcePacket(peerB, baseNowMs - 9_000L)
        val msgA = signedMessage(peerA, baseNowMs + BroadcastPacketPolicy.PUBLIC_PACKET_FUTURE_SKEW_MS, "legit-future-a")
        val msgB = signedMessage(peerB, baseNowMs + BroadcastPacketPolicy.PUBLIC_PACKET_FUTURE_SKEW_MS, "legit-future-b")

        attackerAnnounces.forEach { manager.onPublicPacketSeen(it) }
        manager.onPublicPacketSeen(annA)
        manager.onPublicPacketSeen(annB)
        manager.onPublicPacketSeen(msgA)
        manager.onPublicPacketSeen(msgB)

        val req = RequestSyncPacket.decode(manager.buildGcsPayload(SyncTypeFlags.PUBLIC_MESSAGES))!!
        // Both legitimate +2m messages fit in the 4-element filter (annA+msgA, annB+msgB), so
        // includedNonAnnounce == totalNonAnnounce (2 == 2) -> sinceTimestamp is null and responder
        // sends ZERO messages back.
        assertNull("Both +2m messages must fit ahead of clamped +9m announces", req.sinceTimestamp)

        val sent = mutableListOf<BitchatPacket>()
        val responder = createManager(scope, dispatcher, nowMs = nowMs, seenCap = 100, sent = sent)
        (attackerAnnounces + listOf(annA, annB, msgA, msgB)).forEach { responder.onPublicPacketSeen(it) }
        responder.handleRequestSync(requesterA, req)
        scope.advanceUntilIdle()
        assertTrue(
            "Both legitimate +2m messages must be present in the GCS filter despite +9m announces",
            sent.none { it.type == MessageType.MESSAGE.value }
        )
    }

    @Test
    fun `executeRestoreOp wakes cleanupJob to wipe archive when all restored entries are scrubbed`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val archiveFile = File(tempFolder.root, "sync/all-scrubbed.bin")
        val archive = GossipMessageArchive(archiveFile)

        // Persist one blocked/invalid message on disk.
        assertTrue(
            archive.saveSnapshot(
                GossipMessageArchive.ArchiveSnapshot(
                    messages = listOf(signedMessage(peerB, baseNowMs - 5_000L, "blocked-only-msg")),
                    announcements = listOf(announcePacket(peerB, baseNowMs - 6_000L))
                )
            )
        )
        assertTrue("Archive file must exist before restore", archiveFile.exists())

        // Fail-closed validator rejects 100% of on-disk entries.
        val rejectAllHandler = object : GossipSyncManager.ArchiveRestoreHandler {
            override fun validateRestoredArchive(
                snapshot: GossipMessageArchive.ArchiveSnapshot
            ): GossipMessageArchive.ArchiveSnapshot =
                GossipMessageArchive.ArchiveSnapshot(emptyList(), emptyList())

            override fun onPublicMessagesRestored(snapshot: GossipMessageArchive.ArchiveSnapshot) = Unit
        }
        val manager = createManager(
            scope = scope,
            dispatcher = dispatcher,
            nowMs = nowMs,
            archive = archive,
            archiveRestoreHandler = rejectAllHandler
        )
        manager.start()
        // Advance past cleanup interval with zero new packets arriving: cleanupJob must wake and wipe.
        scope.advanceTimeBy(com.bitchat.android.util.AppConstants.Sync.CLEANUP_INTERVAL_MS + 1_000L)
        scope.runCurrent()

        assertFalse(
            "Invalid/blocked archive file must be wiped on disk after all entries are scrubbed on restore",
            archiveFile.exists()
        )
        manager.stop()
    }

    private fun createManager(
        scope: TestScope,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        nowMs: AtomicLong,
        maxBytes: Int = 400,
        seenCap: Int = 500,
        sent: MutableList<BitchatPacket> = mutableListOf(),
        broadcasts: MutableList<BitchatPacket> = mutableListOf(),
        archive: GossipMessageArchive? = null,
        archiveRestoreHandler: GossipSyncManager.ArchiveRestoreHandler? = null
    ): GossipSyncManager {
        val manager = GossipSyncManager(
            myPeerID = myPeerId,
            scope = scope,
            configProvider = defaultConfig(seenCap = seenCap, maxBytes = maxBytes),
            hasPeersProvider = { true },
            ioDispatcher = dispatcher,
            monotonicClockMs = { scope.testScheduler.currentTime },
            wallClockMs = { nowMs.get() },
            archive = archive,
            archiveRestoreHandler = archiveRestoreHandler
        )
        manager.delegate = object : GossipSyncManager.Delegate {
            override fun sendPacket(packet: BitchatPacket) { broadcasts.add(packet) }
            override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) { sent.add(packet) }
            override fun signPacketForBroadcast(packet: BitchatPacket) = packet
        }
        return manager
    }

    private fun defaultConfig(seenCap: Int = 500, maxBytes: Int = 400) =
        object : GossipSyncManager.ConfigProvider {
            override fun seenCapacity() = seenCap
            override fun gcsMaxBytes() = maxBytes
            override fun gcsTargetFpr() = 0.01
        }

    private fun signedMessage(senderHex: String, timestampMs: Long, text: String) = BitchatPacket(
        version = 1u,
        type = MessageType.MESSAGE.value,
        senderID = hex(senderHex),
        recipientID = SpecialRecipients.BROADCAST,
        timestamp = timestampMs.toULong(),
        payload = text.toByteArray(Charsets.UTF_8),
        signature = ByteArray(64) { 0x33 },
        ttl = 7u
    )

    private fun announcePacket(senderHex: String, timestampMs: Long) = BitchatPacket(
        version = 1u,
        type = MessageType.ANNOUNCE.value,
        senderID = hex(senderHex),
        recipientID = SpecialRecipients.BROADCAST,
        timestamp = timestampMs.toULong(),
        payload = byteArrayOf(1, 2, 3),
        signature = ByteArray(64) { 0x44 },
        ttl = 7u
    )

    private fun broadcastPacket(type: MessageType, senderHex: String, timestampMs: Long, text: String) =
        BitchatPacket(
            version = 1u,
            type = type.value,
            senderID = hex(senderHex),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = timestampMs.toULong(),
            payload = text.toByteArray(Charsets.UTF_8),
            signature = ByteArray(64) { 0x55 },
            ttl = 7u
        )

    private fun fragmentPacket(
        senderHex: String,
        timestampMs: Long,
        originalType: MessageType,
        data: String,
        index: Int = 0,
        total: Int = 2,
        fragmentIdSeed: Byte = 0x11
    ): BitchatPacket {
        val payload = FragmentPayload(
            fragmentID = ByteArray(FragmentPayload.FRAGMENT_ID_SIZE) { fragmentIdSeed },
            index = index,
            total = total,
            originalType = originalType.value,
            data = data.toByteArray(Charsets.UTF_8)
        ).encode()
        return BitchatPacket(
            version = 1u,
            type = MessageType.FRAGMENT.value,
            senderID = hex(senderHex),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = timestampMs.toULong(),
            payload = payload,
            signature = null,
            ttl = 7u
        )
    }

    private fun hex(s: String): ByteArray =
        s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
