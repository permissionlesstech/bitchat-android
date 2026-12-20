package com.bitchat.android.services

import android.content.Context
import android.os.Build
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.util.AppConstants
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Date
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class MessageRouterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val myPeerID = "1111222233334444"
    private val peerID = "aaaabbbbccccdddd"
    private val peerB = "eeff001122334455"
    private val noiseKey = ByteArray(32) { 0x0B }
    private val noiseKeyB = ByteArray(32) { 0x0C }

    private lateinit var context: Context
    private lateinit var mesh: MeshService
    private lateinit var router: MessageRouter
    private lateinit var outboxFile: File
    private lateinit var cipher: InMemoryConversationStorageCipher
    private var fakeTime = 1_000_000L
    private val expired = mutableListOf<String>()

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        AppStateStore.clear()
        val prefs = context.getSharedPreferences(
            "message-router-test-${UUID.randomUUID()}",
            Context.MODE_PRIVATE
        )
        val identityManager = SecureIdentityStateManager(prefs, testOnly = true)
        ContactDirectory.identityManagerProvider = { identityManager }

        mesh = mock()
        whenever(mesh.myPeerID).thenReturn(myPeerID)
        whenever(mesh.getPeerNicknames()).thenReturn(mapOf(peerID to "peer", peerB to "peerB"))

        ContactDirectory.initialize(context) { mesh }

        outboxFile = File(tempFolder.root, "message_outbox/outbox.sealed")
        cipher = InMemoryConversationStorageCipher()

        MessageRouter.disableSchedulerForTesting = true
        MessageRouter.resetForTesting()
        fakeTime = 1_000_000L
        MessageRouter.defaultClock = { fakeTime }
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, cipher) }
        expired.clear()

        router = MessageRouter.getInstance(context, mesh)
        router.clock = { fakeTime }
        router.onMessageExpired = { expired.add(it) }
    }

    @After
    fun tearDown() {
        MessageRouter.resetForTesting()
        MessageRouter.disableSchedulerForTesting = false
        ContactDirectory.identityManagerProvider = { SecureIdentityStateManager(it) }
        AppStateStore.clear()
    }

    @Test
    fun `queued message flushes after peer returns and session establishes`() {
        peerOffline()
        val result = router.sendPrivate("hello", peerID, "peer", "msg-1")

        assertEquals(MessageRouter.RouteResult.QUEUED, result)
        verify(mesh, never()).sendPrivateMessage(any(), any(), any(), anyOrNull())
        verify(mesh, never()).initiateNoiseHandshake(any())

        // Peer reappears without a session: handshake kicked immediately
        peerConnectedNoSession()
        router.onPeersUpdated(listOf(peerID))
        verify(mesh, times(1)).initiateNoiseHandshake(peerID)
        verify(mesh, never()).sendPrivateMessage(any(), any(), any(), anyOrNull())

        // Session established: queued message is sent once and does not double-send before backoff
        peerReady()
        router.onSessionEstablished(peerID)
        verify(mesh, times(1)).sendPrivateMessage("hello", peerID, "peer", "msg-1")

        router.tickOutbox()
        verify(mesh, times(1)).sendPrivateMessage("hello", peerID, "peer", "msg-1")
    }

    @Test
    fun `scheduler retries handshake with capped backoff`() {
        peerConnectedNoSession()
        val result = router.sendPrivate("hello", peerID, "peer", "msg-1")
        assertEquals(MessageRouter.RouteResult.QUEUED, result)
        verify(mesh, times(1)).initiateNoiseHandshake(peerID) // immediate kick at enqueue
        clearInvocations(mesh)

        router.tickOutbox() // backoff (5s) not yet elapsed
        verify(mesh, never()).initiateNoiseHandshake(any())

        fakeTime += 6_000
        router.tickOutbox() // attempt 2, next in 15s
        verify(mesh, times(1)).initiateNoiseHandshake(peerID)

        fakeTime += 7_000
        router.tickOutbox() // too early
        verify(mesh, times(1)).initiateNoiseHandshake(peerID)

        fakeTime += 9_000
        router.tickOutbox() // attempt 3, next in 30s
        verify(mesh, times(2)).initiateNoiseHandshake(peerID)

        fakeTime += 31_000
        router.tickOutbox() // attempt 4, next in 60s
        verify(mesh, times(3)).initiateNoiseHandshake(peerID)

        fakeTime += 61_000
        router.tickOutbox() // attempt 5, capped at 60s
        verify(mesh, times(4)).initiateNoiseHandshake(peerID)
    }

    @Test
    fun `expired entries are dropped and reported`() {
        peerOffline()
        router.sendPrivate("old message", peerID, "peer", "msg-old")

        fakeTime += 86_400_001L
        router.tickOutbox()

        assertEquals(listOf("msg-old"), expired)

        // Nothing left to flush even when the peer becomes reachable
        peerReady()
        router.tickOutbox()
        verify(mesh, never()).sendPrivateMessage(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `outbox cap evicts oldest and preserves order`() {
        peerOffline()
        repeat(101) { i ->
            router.sendPrivate("content-$i", peerID, "peer", "msg-$i")
        }

        assertEquals(listOf("msg-0"), expired)

        peerReady()
        router.onSessionEstablished(peerID)
        verify(mesh, times(100)).sendPrivateMessage(any(), eq(peerID), any(), any())
        verify(mesh, times(1)).sendPrivateMessage("content-1", peerID, "peer", "msg-1")
        verify(mesh, times(1)).sendPrivateMessage("content-100", peerID, "peer", "msg-100")
        verify(mesh, never()).sendPrivateMessage(eq("content-0"), any(), any(), anyOrNull())
    }

    @Test
    fun `peer reappearance without pending messages does not kick handshake`() {
        peerConnectedNoSession()
        router.onPeersUpdated(listOf(peerID))
        verify(mesh, never()).initiateNoiseHandshake(any())
    }

    @Test
    fun `established session flushes directly without handshake retry state`() {
        peerReady()
        val result = router.sendPrivate("direct", peerID, "peer", "msg-direct")
        assertEquals(MessageRouter.RouteResult.MESH, result)
        verify(mesh, times(1)).sendPrivateMessage("direct", peerID, "peer", "msg-direct")
        verify(mesh, never()).initiateNoiseHandshake(any())
    }

    @Test
    fun `scheduler stops with the mesh service and restarts on rebind`() {
        MessageRouter.disableSchedulerForTesting = false
        MessageRouter.resetForTesting()
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, cipher) }
        val running = MessageRouter.getInstance(context, mesh)
        assertTrue(running.isSchedulerRunning)

        running.stopOutboxScheduler()
        assertFalse(running.isSchedulerRunning)

        val rebound = MessageRouter.getInstance(context, mesh)
        assertTrue(rebound.isSchedulerRunning)
    }

    @Test
    fun `persisted queued and unacknowledged messages survive restart and flush on reconnect`() {
        peerOffline()
        assertEquals(MessageRouter.RouteResult.QUEUED, router.sendPrivate("queued-dm", peerID, "peer", "msg-q1"))
        router.flushPersistenceForTesting()
        assertTrue(outboxFile.exists())

        // Simulate process death & restart with a new MessageRouter instance reading the same store.
        MessageRouter.resetForTesting()
        MessageRouter.defaultClock = { fakeTime }
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, cipher) }
        val restarted = MessageRouter.getInstance(context, mesh)
        restarted.clock = { fakeTime }
        restarted.flushPersistenceForTesting()

        assertEquals(1, restarted.pendingMessageCount())

        peerReady()
        restarted.onSessionEstablished(peerID)
        verify(mesh, times(1)).sendPrivateMessage("queued-dm", peerID, "peer", "msg-q1")
    }

    @Test
    fun `acknowledgment removes only matching peer entry and persists removal`() {
        peerReady()
        whenever(mesh.getPeerInfo(peerB)).thenReturn(peerInfo(peerB, isConnected = true, key = noiseKeyB))
        whenever(mesh.hasEstablishedSession(peerB)).thenReturn(true)

        // Same messageID sent to two different peers to test peer-scoped ACK isolation.
        router.sendPrivate("to A", peerID, "peer", "shared-msg")
        router.sendPrivate("to B", peerB, "peerB", "shared-msg")
        assertEquals(2, router.pendingMessageCount())

        // ACK from peerA (via its noiseKeyHex alias) removes ONLY peerA's entry.
        val peerANoiseHex = ContactIdentityResolver.noiseKeyHex(noiseKey)
        router.onMessageAcknowledged("shared-msg", peerANoiseHex)
        assertEquals(1, router.pendingMessageCount())

        // Advance past retry backoff: only peerB's message retries, never peerA's.
        clearInvocations(mesh)
        fakeTime += AppConstants.Router.OUTBOX_RETRY_BACKOFF_MS[0]
        router.tickOutbox()
        verify(mesh, never()).sendPrivateMessage(eq("to A"), any(), any(), anyOrNull())
        verify(mesh, times(1)).sendPrivateMessage("to B", peerB, "peerB", "shared-msg")

        // ACK from peerB clears the remaining entry on disk too.
        router.onMessageAcknowledged("shared-msg", peerB)
        assertEquals(0, router.pendingMessageCount())
        router.flushPersistenceForTesting()

        val reloaded = MessageOutboxStore(outboxFile, cipher).load()
        assertEquals(MessageOutboxStore.LoadResult.Data(emptyList()), reloaded)
    }

    @Test
    fun `unacknowledged send retries with exponential backoff up to max attempts then expires`() {
        peerReady()
        assertEquals(MessageRouter.RouteResult.MESH, router.sendPrivate("retry-me", peerID, "peer", "msg-retry"))
        verify(mesh, times(1)).sendPrivateMessage("retry-me", peerID, "peer", "msg-retry")

        // Advance through attempts 2..8 following OUTBOX_RETRY_BACKOFF_MS.
        for (attempt in 2..AppConstants.Router.OUTBOX_MAX_SEND_ATTEMPTS) {
            val backoff = AppConstants.Router.OUTBOX_RETRY_BACKOFF_MS[
                (attempt - 2).coerceAtMost(AppConstants.Router.OUTBOX_RETRY_BACKOFF_MS.lastIndex)
            ]
            // Just before backoff: no retry
            fakeTime += backoff - 1
            router.tickOutbox()
            verify(mesh, times(attempt - 1)).sendPrivateMessage("retry-me", peerID, "peer", "msg-retry")

            // At backoff: retries once
            fakeTime += 1
            router.tickOutbox()
            verify(mesh, times(attempt)).sendPrivateMessage("retry-me", peerID, "peer", "msg-retry")
        }

        // Still not expired immediately after attempt 8 (gives final ACK window).
        assertTrue(expired.isEmpty())

        // After final backoff window without ACK: expires and never sends attempt 9.
        val finalWait = AppConstants.Router.OUTBOX_RETRY_BACKOFF_MS.last()
        fakeTime += finalWait
        router.tickOutbox()
        assertEquals(listOf("msg-retry"), expired)
        verify(mesh, times(AppConstants.Router.OUTBOX_MAX_SEND_ATTEMPTS))
            .sendPrivateMessage("retry-me", peerID, "peer", "msg-retry")
        assertEquals(0, router.pendingMessageCount())
    }

    @Test
    fun `global cap of 1000 evicts globally oldest across peers`() {
        // Queue 100 messages across 10 peers (= 1000), then 1 more for an 11th peer.
        val peers = (0..10).map { idx -> String.format("%016x", idx + 1) }
        for (p in peers) {
            whenever(mesh.getPeerInfo(p)).thenReturn(null)
            whenever(mesh.hasEstablishedSession(p)).thenReturn(false)
        }

        var seq = 0
        for (peerIdx in 0 until 10) {
            repeat(AppConstants.Router.OUTBOX_MAX_PER_PEER) {
                fakeTime += 10L
                router.sendPrivate("c-$seq", peers[peerIdx], "p$peerIdx", "msg-$seq")
                seq++
            }
        }
        assertEquals(AppConstants.Router.OUTBOX_MAX_TOTAL, router.pendingMessageCount())
        assertTrue(expired.isEmpty())

        // 1001st entry evicts globally oldest ("msg-0").
        fakeTime += 10L
        router.sendPrivate("c-overflow", peers[10], "p10", "msg-overflow")
        assertEquals(AppConstants.Router.OUTBOX_MAX_TOTAL, router.pendingMessageCount())
        assertEquals(listOf("msg-0"), expired)
    }

    @Test
    fun `startup and tick expiry update AppStateStore even without UI listener`() {
        val msg = BitchatMessage(
            id = "msg-headless",
            sender = "me",
            content = "offline",
            timestamp = Date(fakeTime),
            isPrivate = true,
            senderPeerID = peerID,
            deliveryStatus = DeliveryStatus.Sending
        )
        AppStateStore.addPrivateMessage(peerID, msg, forceRead = true)

        peerOffline()
        router.sendPrivate("offline", peerID, "peer", "msg-headless")
        router.flushPersistenceForTesting()

        // Simulate restart 25 hours later with NO onMessageExpired UI callback attached.
        fakeTime += AppConstants.Router.OUTBOX_MESSAGE_TTL_MS + 1_000L
        MessageRouter.resetForTesting()
        MessageRouter.defaultClock = { fakeTime }
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, cipher) }

        val restarted = MessageRouter.getInstance(context, mesh)
        restarted.flushPersistenceForTesting()
        assertEquals(0, restarted.pendingMessageCount())

        val storedMsg = AppStateStore.privateMessages.value.values.flatten().first { it.id == "msg-headless" }
        assertEquals(DeliveryStatus.Failed(MessageRouter.EXPIRED_FAILURE_REASON), storedMsg.deliveryStatus)
    }

    @Test
    fun `panicClear wipes live router and also wipes uninstantiated store on disk`() {
        peerOffline()
        router.sendPrivate("secret", peerID, "peer", "msg-secret")
        router.flushPersistenceForTesting()
        assertTrue(outboxFile.exists())

        // Case 1: live router present
        assertTrue(MessageRouter.panicClear(context))
        assertEquals(0, router.pendingMessageCount())
        assertFalse(outboxFile.exists())

        // Case 2: router never instantiated in this process (disk file exists from prior run)
        assertTrue(
            MessageOutboxStore(outboxFile, cipher).save(
                listOf(PersistedOutboxEntry(peerID, "secret2", "peer", "msg-secret-2", fakeTime))
            )
        )
        assertTrue(outboxFile.exists())

        MessageRouter.resetForTesting()
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, cipher) }
        assertTrue(MessageRouter.tryGetInstance() == null)

        assertTrue(MessageRouter.panicClear(context))
        assertFalse(outboxFile.exists())
        assertEquals(MessageOutboxStore.LoadResult.Empty, MessageOutboxStore(outboxFile, cipher).load())
    }

    @Test
    fun `outbox persistence runs off the calling thread and preserves mutation order`() {
        val callerThread = Thread.currentThread()
        val encryptThreads = java.util.Collections.synchronizedList(mutableListOf<Thread>())
        val trackingCipher = object : ConversationStorageCipher {
            private val delegate = InMemoryConversationStorageCipher()
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                encryptThreads.add(Thread.currentThread())
                return delegate.encrypt(plaintext, associatedData)
            }

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray =
                delegate.decrypt(envelope, associatedData)

            override fun destroyKey() = delegate.destroyKey()
        }

        MessageRouter.resetForTesting()
        MessageRouter.defaultClock = { fakeTime }
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, trackingCipher) }
        val asyncRouter = MessageRouter.getInstance(context, mesh)
        asyncRouter.clock = { fakeTime }

        peerOffline()
        asyncRouter.sendPrivate("msg-1", peerID, "peer", "m1")
        asyncRouter.sendPrivate("msg-2", peerID, "peer", "m2")
        asyncRouter.onMessageAcknowledged("m1", peerID)
        asyncRouter.flushPersistenceForTesting()

        assertTrue("Expected at least one encrypted outbox write", encryptThreads.isNotEmpty())
        assertTrue(
            "Outbox encryption/write must never run on the caller thread",
            encryptThreads.none { it === callerThread }
        )

        val reloaded = MessageOutboxStore(outboxFile, trackingCipher).load()
        assertTrue(reloaded is MessageOutboxStore.LoadResult.Data)
        val entries = (reloaded as MessageOutboxStore.LoadResult.Data).entries
        assertEquals(listOf("m2"), entries.map { it.messageID })
    }

    @Test
    fun `transient save failure retries with backoff on enqueue and final ack without extra mutations`() {
        var failEncrypt = false
        val flakyCipher = object : ConversationStorageCipher {
            private val delegate = InMemoryConversationStorageCipher()
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                if (failEncrypt) throw RuntimeException("Keystore transiently unavailable")
                return delegate.encrypt(plaintext, associatedData)
            }

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray =
                delegate.decrypt(envelope, associatedData)

            override fun destroyKey() = delegate.destroyKey()
        }

        MessageRouter.resetForTesting()
        MessageRouter.defaultClock = { fakeTime }
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, flakyCipher) }
        val flakyRouter = MessageRouter.getInstance(context, mesh)
        flakyRouter.clock = { fakeTime }
        // Complete initial empty load while storage is healthy (so isLoadDeferred stays false).
        flakyRouter.flushPersistenceForTesting()

        // Enqueue while encrypt fails transiently: outbox is dirty in memory, file not written yet.
        failEncrypt = true
        peerOffline()
        assertEquals(MessageRouter.RouteResult.QUEUED, flakyRouter.sendPrivate("survive-me", peerID, "peer", "m-flaky"))
        flakyRouter.flushPersistenceForTesting()
        assertFalse(outboxFile.exists())

        // Storage recovers, but backoff has not elapsed yet: tick does not retry early.
        failEncrypt = false
        flakyRouter.tickOutbox(fakeTime + AppConstants.Router.HANDSHAKE_RETRY_BACKOFF_MS[0] - 1L)
        flakyRouter.flushPersistenceForTesting()
        assertFalse(outboxFile.exists())

        // Once backoff elapses, tick retries the failed save with no new message mutations.
        fakeTime += AppConstants.Router.HANDSHAKE_RETRY_BACKOFF_MS[0]
        flakyRouter.tickOutbox(fakeTime)
        flakyRouter.flushPersistenceForTesting()
        assertTrue(outboxFile.exists())
        val afterEnqueue = MessageOutboxStore(outboxFile, flakyCipher).load() as MessageOutboxStore.LoadResult.Data
        assertEquals(listOf("m-flaky"), afterEnqueue.entries.map { it.messageID })

        // Now ACK the only message while encrypt fails transiently: queue is empty in memory,
        // but disk still holds m-flaky until the dirty empty-save retries after backoff.
        failEncrypt = true
        flakyRouter.onMessageAcknowledged("m-flaky", peerID)
        flakyRouter.flushPersistenceForTesting()
        assertEquals(0, flakyRouter.pendingMessageCount())
        val staleOnDisk = MessageOutboxStore(outboxFile, flakyCipher).load() as MessageOutboxStore.LoadResult.Data
        assertEquals(listOf("m-flaky"), staleOnDisk.entries.map { it.messageID })

        // Storage recovers and backoff elapses: tick flushes the empty snapshot so m-flaky cannot resurrect.
        failEncrypt = false
        fakeTime += AppConstants.Router.HANDSHAKE_RETRY_BACKOFF_MS[0]
        flakyRouter.tickOutbox(fakeTime)
        flakyRouter.flushPersistenceForTesting()
        val afterAckRetry = MessageOutboxStore(outboxFile, flakyCipher).load() as MessageOutboxStore.LoadResult.Data
        assertTrue(afterAckRetry.entries.isEmpty())
    }

    private fun peerOffline() {
        whenever(mesh.getPeerInfo(peerID)).thenReturn(peerInfo(peerID, isConnected = false, key = noiseKey))
        whenever(mesh.hasEstablishedSession(peerID)).thenReturn(false)
    }

    private fun peerConnectedNoSession() {
        whenever(mesh.getPeerInfo(peerID)).thenReturn(peerInfo(peerID, isConnected = true, key = noiseKey))
        whenever(mesh.hasEstablishedSession(peerID)).thenReturn(false)
    }

    private fun peerReady() {
        whenever(mesh.getPeerInfo(peerID)).thenReturn(peerInfo(peerID, isConnected = true, key = noiseKey))
        whenever(mesh.hasEstablishedSession(peerID)).thenReturn(true)
    }

    private fun peerInfo(id: String, isConnected: Boolean, key: ByteArray) = PeerInfo(
        id = id,
        nickname = "peer",
        isConnected = isConnected,
        isDirectConnection = true,
        noisePublicKey = key,
        signingPublicKey = ByteArray(32) { 0x0A },
        isVerifiedNickname = false,
        lastSeen = System.currentTimeMillis()
    )
}
