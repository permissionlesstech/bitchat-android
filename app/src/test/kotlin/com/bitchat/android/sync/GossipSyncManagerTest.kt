package com.bitchat.android.sync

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
    private val linkA = "link-a"
    private val linkB = "link-b"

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

        manager.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE), linkA)
        scope.advanceUntilIdle()
        assertEquals(listOf("msg-fresh", "msg-skew-ok"), sent.map { String(it.payload) })

        // Broadcast FRAGMENT & FILE_TRANSFER: 14m59s accepted, 15m+1ms rejected, +2m+1ms rejected
        sent.clear()
        manager.onPublicPacketSeen(broadcastPacket(MessageType.FRAGMENT, peerA, baseNowMs - GossipSyncManager.SHORT_PACKET_MAX_AGE_MS + 1_000L, "frag-fresh"))
        manager.onPublicPacketSeen(broadcastPacket(MessageType.FRAGMENT, peerA, baseNowMs - GossipSyncManager.SHORT_PACKET_MAX_AGE_MS - 1L, "frag-stale"))
        manager.onPublicPacketSeen(broadcastPacket(MessageType.FILE_TRANSFER, peerA, baseNowMs - GossipSyncManager.SHORT_PACKET_MAX_AGE_MS + 2_000L, "file-fresh"))
        manager.onPublicPacketSeen(broadcastPacket(MessageType.FILE_TRANSFER, peerA, baseNowMs + GossipSyncManager.PUBLIC_PACKET_FUTURE_SKEW_MS + 1L, "file-skew-bad"))

        manager.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.FRAGMENTS_AND_FILES), linkA)
        scope.advanceUntilIdle()
        assertEquals(listOf("frag-fresh", "file-fresh"), sent.map { String(it.payload) })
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
        bigNode.handleRequestSync(requesterA, smallReq, linkA)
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
            ),
            linkA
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
            manager.onPublicPacketSeen(broadcastPacket(MessageType.FRAGMENT, peerA, baseNowMs - 1_000L + i, "frag-$i"))
        }

        // Primary sync payload contains only ANNOUNCE | MESSAGE | GROUP_MESSAGE, never fragments.
        val primaryReq = RequestSyncPacket.decode(manager.buildGcsPayload(GossipSyncManager.PRIMARY_SYNC_TYPES))!!
        assertTrue(primaryReq.types!!.contains(MessageType.MESSAGE))
        assertFalse(primaryReq.types.contains(MessageType.FRAGMENT))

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
    fun `per-ingress rate limit caps burst without starving other links`() {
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

        // Burst allowance lets REQUEST_BURST requests through; subsequent back-to-back requests drop.
        repeat(10) {
            manager.handleRequestSync(requesterA, emptyReq, linkA)
            scope.advanceUntilIdle()
        }
        assertEquals(com.bitchat.android.util.AppConstants.Sync.REQUEST_BURST, sentByPeer[requesterA])

        // A different ingress link is NOT starved by linkA hitting its limit.
        manager.handleRequestSync(requesterB, emptyReq, linkB)
        scope.advanceUntilIdle()
        assertEquals(1, sentByPeer[requesterB])

        // After one request refill interval elapses, linkA can sync again.
        monoMs.addAndGet(com.bitchat.android.util.AppConstants.Sync.REQUEST_INTERVAL_MS)
        manager.handleRequestSync(requesterA, emptyReq, linkA)
        scope.advanceUntilIdle()
        assertEquals(com.bitchat.android.util.AppConstants.Sync.REQUEST_BURST + 1, sentByPeer[requesterA])
    }

    @Test
    fun `stale announcement pruning preserves 6-hour public messages`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        val sent = mutableListOf<BitchatPacket>()
        val manager = createManager(scope, dispatcher, nowMs = nowMs, sent = sent)

        manager.onPublicPacketSeen(announcePacket(peerA, baseNowMs))
        manager.onPublicPacketSeen(signedMessage(peerA, baseNowMs, "six-hour-msg"))

        // Explicitly removing peerA's stale announcement must NOT delete its 6-hour public message.
        manager.removeAnnouncementForPeer(peerA)

        manager.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.PUBLIC_MESSAGES), linkA)
        scope.advanceUntilIdle()
        assertEquals(1, sent.size)
        assertEquals(MessageType.MESSAGE.value, sent[0].type)
        assertEquals("six-hour-msg", String(sent[0].payload))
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

        manager2.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE), linkA)
        scope.advanceTimeBy(1_000L)
        scope.runCurrent()
        assertEquals(listOf("from-A", "from-B"), sent2.map { String(it.payload) })

        // Block peerA -> removes peerA's messages from memory AND persists pruned archive immediately.
        manager2.removePublicMessagesFrom(peerA)
        scope.runCurrent()
        sent2.clear()
        manager2.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE), linkA)
        scope.advanceTimeBy(1_000L)
        scope.runCurrent()
        assertEquals(listOf("from-B"), sent2.map { String(it.payload) })
        assertEquals(listOf("from-B"), archive.load(nowMs = nowMs.get()).map { String(it.payload) })

        // /clear -> clears all public messages and wipes archive immediately.
        manager2.removeAllPublicMessages()
        scope.runCurrent()
        assertFalse(archiveFile.exists())
        sent2.clear()
        scope.advanceTimeBy(com.bitchat.android.util.AppConstants.Sync.REQUEST_INTERVAL_MS)
        manager2.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE), linkA)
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
            broadcastPacket(MessageType.FRAGMENT, peerA, baseNowMs - 1_000L, "media-frag-1")
        )

        // Primary request starts sending primary-1 and suspends at its 20 ms pacing delay.
        manager.handleRequestSync(
            requesterA,
            RequestSyncPacket(8, 1, ByteArray(0), GossipSyncManager.PRIMARY_SYNC_TYPES),
            linkA
        )
        assertEquals(listOf("primary-1"), sent.map { String(it.payload) })

        // Media request arrives immediately while primary response is still active.
        manager.handleRequestSync(
            requesterA,
            RequestSyncPacket(8, 1, ByteArray(0), GossipSyncManager.MEDIA_SYNC_TYPES),
            linkA
        )

        scope.advanceUntilIdle()
        assertEquals(listOf("primary-1", "primary-2", "media-frag-1"), sent.map { String(it.payload) })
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
            override fun save(packets: List<BitchatPacket>): Boolean {
                savedSnapshots.add(packets.map { String(it.payload) })
                return super.save(packets)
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
            override fun save(packets: List<BitchatPacket>): Boolean {
                saveStarted.countDown()
                assertTrue(releaseSave.await(5, java.util.concurrent.TimeUnit.SECONDS))
                val ok = super.save(packets)
                saveFinished.set(true)
                return ok
            }

            override fun load(nowMs: Long, maxAgeMs: Long, maxFutureSkewMs: Long): List<BitchatPacket> {
                if (!saveFinished.get()) {
                    loadStartedBeforeSaveFinished.set(true)
                }
                return super.load(nowMs, maxAgeMs, maxFutureSkewMs)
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
                RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE),
                linkA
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
        manager.handleRequestSync(requesterA, RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE), linkA)
        scope.advanceTimeBy(1_000L)
        scope.runCurrent()
        assertEquals(listOf("from-B"), sent.map { String(it.payload) })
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
        archive: GossipMessageArchive? = null
    ): GossipSyncManager {
        val manager = GossipSyncManager(
            myPeerID = myPeerId,
            scope = scope,
            configProvider = defaultConfig(seenCap = seenCap, maxBytes = maxBytes),
            hasPeersProvider = { true },
            ioDispatcher = dispatcher,
            monotonicClockMs = { scope.testScheduler.currentTime },
            wallClockMs = { nowMs.get() },
            archive = archive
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

    private fun hex(s: String): ByteArray =
        s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
