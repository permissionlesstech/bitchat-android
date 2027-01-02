package com.bitchat.android.services

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Build
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.nostr.NostrPeerInteropStore
import com.bitchat.android.nostr.NostrPeerWireMode
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.NostrTransport
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.MessageRouter.InternetSendResult
import com.bitchat.android.util.AppConstants
import kotlinx.coroutines.flow.MutableStateFlow
import java.security.KeyStoreException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
        runCatching { FavoritesPersistenceService.resetForTesting() }
        NostrPeerInteropStore.shared.resetForTesting()
        GeohashConversationRegistry.clear()
        DataManager(context).clearAllData()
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

    @Test
    fun `mutual favorite with STANDARD_NIP17_PLAINTEXT sends once without retry spam and drops oversized`() {
        val nostrTransport = mock<NostrTransport>()
        val peerIdentity = setupMutualFavoriteWithNostr(noiseKey, peerID, "peer")
        NostrPeerInteropStore.shared.recordMode(
            NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT,
            peerIdentity.publicKeyHex
        )

        val nip17Router = createRouterWithMocks(
            nostrTransport = nostrTransport,
            nostrReady = { true }
        )
        peerOffline()

        // Oversized plain NIP-17 payload is dropped immediately and never sent or queued.
        val overLimit = "a".repeat(NostrProtocol.MAX_STANDARD_NIP17_PLAINTEXT_BYTES + 1)
        assertEquals(
            MessageRouter.RouteResult.DROPPED,
            nip17Router.sendPrivate(overLimit, peerID, "peer", "msg-oversized")
        )
        verify(nostrTransport, never()).sendPrivateMessage(any(), any(), any(), any())
        assertEquals(0, nip17Router.pendingMessageCount())

        // Valid plain NIP-17 payload routes via Nostr ONCE, is NOT enqueued for ACK retries, and never expires.
        assertEquals(
            MessageRouter.RouteResult.NOSTR,
            nip17Router.sendPrivate("hello plain nip17", peerID, "peer", "msg-plain")
        )
        verify(nostrTransport, times(1)).sendPrivateMessage(
            eq("hello plain nip17"),
            any(),
            eq("peer"),
            eq("msg-plain")
        )
        assertEquals(0, nip17Router.pendingMessageCount())

        // Advance past all retry windows and 24h TTL: never retried, never marked Failed.
        for (backoff in AppConstants.Router.NOSTR_OUTBOX_RETRY_BACKOFF_MS) {
            fakeTime += backoff + 1_000L
            nip17Router.tickOutbox(fakeTime)
        }
        fakeTime += AppConstants.Router.OUTBOX_MESSAGE_TTL_MS + 1_000L
        nip17Router.tickOutbox(fakeTime)

        verify(nostrTransport, times(1)).sendPrivateMessage(
            eq("hello plain nip17"),
            any(),
            eq("peer"),
            eq("msg-plain")
        )
        assertTrue(expired.isEmpty())
    }

    @Test
    fun `queued mutual favorite DM transitioning to STANDARD_NIP17_PLAINTEXT flushes once and drops oversized`() {
        val nostrTransport = mock<NostrTransport>()
        var relaysConnected = false
        val peerIdentity = setupMutualFavoriteWithNostr(noiseKey, peerID, "peer")
        val transitionRouter = createRouterWithMocks(
            nostrTransport = nostrTransport,
            nostrReady = { relaysConnected }
        )
        peerOffline()

        val validMsg = BitchatMessage(
            id = "msg-queued-valid",
            sender = "me",
            content = "queued before nip17",
            timestamp = Date(fakeTime),
            isPrivate = true,
            senderPeerID = myPeerID,
            deliveryStatus = DeliveryStatus.Sending
        )
        AppStateStore.addPrivateMessage(peerID, validMsg, forceRead = true)

        val overLimit = "x".repeat(NostrProtocol.MAX_STANDARD_NIP17_PLAINTEXT_BYTES + 1)
        assertEquals(
            MessageRouter.RouteResult.QUEUED,
            transitionRouter.sendPrivate("queued before nip17", peerID, "peer", "msg-queued-valid")
        )
        assertEquals(
            MessageRouter.RouteResult.QUEUED,
            transitionRouter.sendPrivate(overLimit, peerID, "peer", "msg-queued-big")
        )
        assertEquals(2, transitionRouter.pendingMessageCount())

        // Peer switches to STANDARD_NIP17_PLAINTEXT before relays reconnect.
        NostrPeerInteropStore.shared.recordMode(
            NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT,
            peerIdentity.publicKeyHex
        )

        relaysConnected = true
        transitionRouter.onNostrConnected()

        // Oversized entry dropped with notifyExpired; valid entry sent ONCE and removed from outbox.
        assertEquals(listOf("msg-queued-big"), expired)
        verify(nostrTransport, times(1)).sendPrivateMessage(
            eq("queued before nip17"),
            any(),
            eq("peer"),
            eq("msg-queued-valid")
        )
        verify(nostrTransport, never()).sendPrivateMessage(eq(overLimit), any(), any(), any())
        assertEquals(0, transitionRouter.pendingMessageCount())

        val storedValid = AppStateStore.privateMessages.value.values.flatten()
            .first { it.id == "msg-queued-valid" }
        assertEquals(DeliveryStatus.Sent, storedValid.deliveryStatus)

        // Later ticks never resend or expire the delivered plain NIP-17 DM.
        fakeTime += AppConstants.Router.OUTBOX_MESSAGE_TTL_MS + 1_000L
        transitionRouter.tickOutbox(fakeTime)
        verify(nostrTransport, times(1)).sendPrivateMessage(
            eq("queued before nip17"),
            any(),
            eq("peer"),
            eq("msg-queued-valid")
        )
        assertEquals(listOf("msg-queued-big"), expired)
    }

    @Test
    fun `offline mutual favorite DM queues with zero attempts, survives 23h59m offline, and flushes on reconnect`() {
        val nostrTransport = mock<NostrTransport>()
        var relaysConnected = false
        setupMutualFavoriteWithNostr(noiseKey, peerID, "peer")
        val offlineRouter = createRouterWithMocks(
            nostrTransport = nostrTransport,
            nostrReady = { relaysConnected }
        )
        peerOffline()

        val msg = BitchatMessage(
            id = "msg-offline-24h",
            sender = "me",
            content = "airplane mode",
            timestamp = Date(fakeTime),
            isPrivate = true,
            senderPeerID = myPeerID,
            deliveryStatus = DeliveryStatus.Sending
        )
        AppStateStore.addPrivateMessage(peerID, msg, forceRead = true)

        assertEquals(
            MessageRouter.RouteResult.QUEUED,
            offlineRouter.sendPrivate("airplane mode", peerID, "peer", "msg-offline-24h")
        )
        verify(nostrTransport, never()).sendPrivateMessage(any(), any(), any(), any())

        // Simulate 23 hours 59 minutes offline with periodic scheduler ticks: zero sends, zero expiry.
        val twentyThreeHours59MinMs = AppConstants.Router.OUTBOX_MESSAGE_TTL_MS - 60_000L
        val stepMs = 15 * 60_000L
        var elapsed = 0L
        while (elapsed + stepMs <= twentyThreeHours59MinMs) {
            fakeTime += stepMs
            elapsed += stepMs
            offlineRouter.tickOutbox(fakeTime)
        }
        fakeTime += (twentyThreeHours59MinMs - elapsed)
        offlineRouter.tickOutbox(fakeTime)

        verify(nostrTransport, never()).sendPrivateMessage(any(), any(), any(), any())
        assertTrue(expired.isEmpty())
        assertEquals(1, offlineRouter.pendingMessageCount())

        // Relays reconnect at 23h59m: flushes immediately and marks Sent.
        relaysConnected = true
        offlineRouter.onNostrConnected()

        verify(nostrTransport, times(1)).sendPrivateMessage(
            eq("airplane mode"),
            any(),
            eq("peer"),
            eq("msg-offline-24h")
        )
        val stored = AppStateStore.privateMessages.value.values.flatten()
            .first { it.id == "msg-offline-24h" }
        assertEquals(DeliveryStatus.Sent, stored.deliveryStatus)
    }

    @Test
    fun `reactive Nostr relay flow flushes queued mutual favorite DM on false-to-true reconnect`() {
        val sentLatch = CountDownLatch(1)
        val nostrTransport = mock<NostrTransport>()
        whenever(nostrTransport.sendPrivateMessage(any(), any(), any(), any())).thenAnswer {
            sentLatch.countDown()
        }
        val relayConnectedFlow = MutableStateFlow(false)
        setupMutualFavoriteWithNostr(noiseKey, peerID, "peer")
        peerOffline()

        MessageRouter.disableSchedulerForTesting = false
        MessageRouter.resetForTesting()
        MessageRouter.defaultClock = { fakeTime }
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, cipher) }
        MessageRouter.nostrTransportFactory = { nostrTransport }
        MessageRouter.nostrReadyProvider = { relayConnectedFlow.value }
        MessageRouter.nostrRelayConnectedFlowProvider = { relayConnectedFlow }

        val reactiveRouter = MessageRouter.getInstance(context, mesh)
        reactiveRouter.clock = { fakeTime }

        assertEquals(
            MessageRouter.RouteResult.QUEUED,
            reactiveRouter.sendPrivate("wait for relay", peerID, "peer", "msg-reactive")
        )
        verify(nostrTransport, never()).sendPrivateMessage(any(), any(), any(), any())

        relayConnectedFlow.value = true
        assertTrue("Expected queued DM to flush on relay reconnect", sentLatch.await(3, TimeUnit.SECONDS))
        verify(nostrTransport, times(1)).sendPrivateMessage(
            eq("wait for relay"),
            any(),
            eq("peer"),
            eq("msg-reactive")
        )
    }

    @Test
    fun `online Nostr BitChat DM uses slow store-and-forward cadence and survives offline recipient past 78m`() {
        val nostrTransport = mock<NostrTransport>()
        setupMutualFavoriteWithNostr(noiseKey, peerID, "peer")
        val nostrRouter = createRouterWithMocks(
            nostrTransport = nostrTransport,
            nostrReady = { true }
        )
        peerOffline()

        assertEquals(
            MessageRouter.RouteResult.NOSTR,
            nostrRouter.sendPrivate("recipient asleep", peerID, "peer", "msg-nostr-cadence")
        )
        verify(nostrTransport, times(1)).sendPrivateMessage(
            eq("recipient asleep"),
            any(),
            eq("peer"),
            eq("msg-nostr-cadence")
        )

        // Advance through attempts 2..8 following NOSTR_OUTBOX_RETRY_BACKOFF_MS.
        for (attempt in 2..AppConstants.Router.OUTBOX_MAX_SEND_ATTEMPTS) {
            val backoff = AppConstants.Router.NOSTR_OUTBOX_RETRY_BACKOFF_MS[
                (attempt - 2).coerceAtMost(AppConstants.Router.NOSTR_OUTBOX_RETRY_BACKOFF_MS.lastIndex)
            ]
            fakeTime += backoff - 1
            nostrRouter.tickOutbox(fakeTime)
            verify(nostrTransport, times(attempt - 1)).sendPrivateMessage(
                eq("recipient asleep"),
                any(),
                eq("peer"),
                eq("msg-nostr-cadence")
            )

            fakeTime += 1
            nostrRouter.tickOutbox(fakeTime)
            verify(nostrTransport, times(attempt)).sendPrivateMessage(
                eq("recipient asleep"),
                any(),
                eq("peer"),
                eq("msg-nostr-cadence")
            )
        }

        // Well past 78m (at 16h42m) and right up to 24h TTL: never sends attempt 9 and never spuriously fails!
        val elapsedSoFar = AppConstants.Router.NOSTR_OUTBOX_RETRY_BACKOFF_MS.sum()
        assertTrue("Nostr retry schedule must span well beyond 78m", elapsedSoFar > 10L * 3_600_000L)
        fakeTime += (AppConstants.Router.OUTBOX_MESSAGE_TTL_MS - elapsedSoFar)
        nostrRouter.tickOutbox(fakeTime)
        assertTrue(expired.isEmpty())
        assertEquals(1, nostrRouter.pendingMessageCount())
        verify(nostrTransport, times(AppConstants.Router.OUTBOX_MAX_SEND_ATTEMPTS))
            .sendPrivateMessage(eq("recipient asleep"), any(), eq("peer"), eq("msg-nostr-cadence"))

        // Past 24h TTL without ACK: expires cleanly.
        fakeTime += 1L
        nostrRouter.tickOutbox(fakeTime)
        assertEquals(listOf("msg-nostr-cadence"), expired)
        assertEquals(0, nostrRouter.pendingMessageCount())
    }

    @Test
    fun `cancelOutboxFor removes matching peer aliases, clears handshake state, and persists removal`() {
        peerConnectedNoSession()
        whenever(mesh.getPeerInfo(peerB)).thenReturn(peerInfo(peerB, isConnected = false, key = noiseKeyB))
        whenever(mesh.hasEstablishedSession(peerB)).thenReturn(false)

        assertEquals(MessageRouter.RouteResult.QUEUED, router.sendPrivate("to A", peerID, "peer", "msg-a1"))
        assertEquals(MessageRouter.RouteResult.QUEUED, router.sendPrivate("to B", peerB, "peerB", "msg-b1"))
        verify(mesh, times(1)).initiateNoiseHandshake(peerID)
        clearInvocations(mesh)

        // Cancel using noiseKeyHex alias of peerID.
        val removed = router.cancelOutboxFor(ContactIdentityResolver.noiseKeyHex(noiseKey))
        assertEquals(1, removed)
        assertEquals(1, router.pendingMessageCount())
        assertTrue("Intentional cancellation must not report expiry failure", expired.isEmpty())

        // Handshakes and flushes must not happen for cancelled peer.
        fakeTime += 60_000L
        router.tickOutbox(fakeTime)
        verify(mesh, never()).initiateNoiseHandshake(peerID)
        peerReady()
        router.onSessionEstablished(peerID)
        verify(mesh, never()).sendPrivateMessage(eq("to A"), any(), any(), anyOrNull())

        // Persistence only retains peerB's entry.
        router.flushPersistenceForTesting()
        val reloaded = MessageOutboxStore(outboxFile, cipher).load() as MessageOutboxStore.LoadResult.Data
        assertEquals(listOf("msg-b1"), reloaded.entries.map { it.messageID })
    }

    @Test
    fun `cancelOutboxFor during deferred Keystore load prevents resurrection on Keystore recovery`() {
        val backingCipher = InMemoryConversationStorageCipher()
        var locked = false
        val lockableCipher = object : ConversationStorageCipher {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                if (locked) throw KeyStoreException("Keystore locked")
                return backingCipher.encrypt(plaintext, associatedData)
            }

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                if (locked) throw KeyStoreException("Keystore locked")
                return backingCipher.decrypt(envelope, associatedData)
            }

            override fun destroyKey() = backingCipher.destroyKey()
        }

        val canonicalA = ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey)
        val canonicalB = ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKeyB)
        assertTrue(
            MessageOutboxStore(outboxFile, lockableCipher).save(
                listOf(
                    PersistedOutboxEntry(canonicalA, "secret A", "peer", "msg-a", fakeTime),
                    PersistedOutboxEntry(canonicalB, "keep B", "peerB", "msg-b", fakeTime)
                )
            )
        )

        // Restart while Keystore is locked -> deferred load.
        locked = true
        peerOffline()
        whenever(mesh.getPeerInfo(peerB)).thenReturn(peerInfo(peerB, isConnected = false, key = noiseKeyB))
        MessageRouter.resetForTesting()
        MessageRouter.defaultClock = { fakeTime }
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, lockableCipher) }
        val deferredRouter = MessageRouter.getInstance(context, mesh)
        deferredRouter.clock = { fakeTime }
        deferredRouter.flushPersistenceForTesting()

        // Cancel peerID while Keystore is still locked.
        deferredRouter.cancelOutboxFor(peerID)

        // Unlock Keystore and trigger deferred reconciliation.
        locked = false
        fakeTime += AppConstants.Router.HANDSHAKE_RETRY_BACKOFF_MS[0]
        deferredRouter.tickOutbox(fakeTime)
        deferredRouter.flushPersistenceForTesting()

        assertEquals(1, deferredRouter.pendingMessageCount())
        val persisted = MessageOutboxStore(outboxFile, lockableCipher).load() as MessageOutboxStore.LoadResult.Data
        assertEquals(listOf("msg-b"), persisted.entries.map { it.messageID })
    }

    @Test
    fun `blocked peer defense-in-depth drops sends, purges outbox, and suppresses flushes and handshakes`() {
        peerOffline()
        assertEquals(MessageRouter.RouteResult.QUEUED, router.sendPrivate("before block", peerID, "peer", "msg-1"))
        assertEquals(1, router.pendingMessageCount())

        val dataManager = DataManager(context)
        dataManager.addBlockedUser(ContactIdentityResolver.fingerprintHex(noiseKey))

        // Peer comes back online: tick, peer update, and session established must NOT send or kick handshake.
        peerConnectedNoSession()
        router.onPeersUpdated(listOf(peerID))
        verify(mesh, never()).initiateNoiseHandshake(peerID)
        assertEquals(0, router.pendingMessageCount())

        // Re-enqueue attempt directly via sendPrivate is dropped.
        peerReady()
        assertEquals(
            MessageRouter.RouteResult.DROPPED,
            router.sendPrivate("after block", peerID, "peer", "msg-2")
        )
        verify(mesh, never()).sendPrivateMessage(any(), any(), any(), anyOrNull())
        assertEquals(0, router.pendingMessageCount())

        // Purged state is persisted so blocked messages do not survive restart.
        router.flushPersistenceForTesting()
        val persisted = MessageOutboxStore(outboxFile, cipher).load() as MessageOutboxStore.LoadResult.Data
        assertTrue(persisted.entries.isEmpty())
    }

    @Test
    fun `geohash DM to blocked Nostr pubkey is dropped before NostrTransport dispatch`() {
        val nostrTransport = mock<NostrTransport>()
        val nostrRouter = createRouterWithMocks(nostrTransport = nostrTransport, nostrReady = { true })
        val blockedPubkey = "a1b2c3d4e5f60718".repeat(4)
        val alias = "nostr_${blockedPubkey.take(16)}"
        GeohashConversationRegistry.set(alias, "s000", blockedPubkey)

        // Unblocked geohash DM routes normally via Nostr.
        assertEquals(
            MessageRouter.RouteResult.NOSTR,
            nostrRouter.sendPrivate("hello geo", alias, "geo-peer", "msg-geo-ok")
        )
        verify(nostrTransport, times(1))
            .sendPrivateMessageGeohash("hello geo", blockedPubkey, "msg-geo-ok", "s000")
        clearInvocations(nostrTransport)

        // Block the Nostr pubkey: subsequent geohash DM MUST be dropped and never sent.
        DataManager(context).addGeohashBlockedUser(blockedPubkey)
        assertEquals(
            MessageRouter.RouteResult.DROPPED,
            nostrRouter.sendPrivate("blocked geo", alias, "geo-peer", "msg-geo-blocked")
        )
        verify(nostrTransport, never()).sendPrivateMessageGeohash(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `fast synchronous and concurrent ACKs during mesh sendPrivate remove outbox entry cleanly`() {
        peerReady()
        whenever(mesh.sendPrivateMessage(eq("fast-sync"), eq(peerID), eq("peer"), eq("msg-fast-sync")))
            .thenAnswer {
                router.onMessageAcknowledged("msg-fast-sync", peerID)
            }
        assertEquals(
            MessageRouter.RouteResult.MESH,
            router.sendPrivate("fast-sync", peerID, "peer", "msg-fast-sync")
        )
        assertEquals(0, router.pendingMessageCount())

        whenever(mesh.sendPrivateMessage(eq("fast-async"), eq(peerID), eq("peer"), eq("msg-fast-async")))
            .thenAnswer {
                val ackDone = CountDownLatch(1)
                Thread {
                    router.onMessageAcknowledged("msg-fast-async", peerID)
                    ackDone.countDown()
                }.start()
                assertTrue("Cross-thread ACK must not deadlock on MessageRouter monitor", ackDone.await(3, TimeUnit.SECONDS))
            }
        assertEquals(
            MessageRouter.RouteResult.MESH,
            router.sendPrivate("fast-async", peerID, "peer", "msg-fast-async")
        )
        assertEquals(0, router.pendingMessageCount())
    }

    @Test
    fun `fast ACK during online Nostr BitChatAcked sendPrivate removes outbox entry cleanly`() {
        val nostrTransport = mock<NostrTransport>()
        setupMutualFavoriteWithNostr(noiseKey, peerID, "peer")
        val nostrRouter = createRouterWithMocks(nostrTransport = nostrTransport, nostrReady = { true })
        peerOffline()

        whenever(nostrTransport.sendPrivateMessage(eq("fast-nostr"), any(), eq("peer"), eq("msg-fast-nostr")))
            .thenAnswer {
                val ackDone = CountDownLatch(1)
                Thread {
                    nostrRouter.onMessageAcknowledged("msg-fast-nostr", peerID)
                    ackDone.countDown()
                }.start()
                assertTrue("Cross-thread Nostr ACK must not deadlock", ackDone.await(3, TimeUnit.SECONDS))
            }

        assertEquals(
            MessageRouter.RouteResult.NOSTR,
            nostrRouter.sendPrivate("fast-nostr", peerID, "peer", "msg-fast-nostr")
        )
        assertEquals(0, nostrRouter.pendingMessageCount())
    }

    @Test
    fun `concurrent cancelOutboxFor and clearAllAndWipe during sendPrivate are not resurrected`() {
        peerReady()
        whenever(mesh.sendPrivateMessage(eq("race-cancel"), eq(peerID), eq("peer"), eq("msg-race-cancel")))
            .thenAnswer {
                val cancelDone = CountDownLatch(1)
                Thread {
                    router.cancelOutboxFor(peerID)
                    cancelDone.countDown()
                }.start()
                assertTrue(cancelDone.await(3, TimeUnit.SECONDS))
            }
        assertEquals(
            MessageRouter.RouteResult.MESH,
            router.sendPrivate("race-cancel", peerID, "peer", "msg-race-cancel")
        )
        assertEquals(0, router.pendingMessageCount())

        whenever(mesh.sendPrivateMessage(eq("race-wipe"), eq(peerID), eq("peer"), eq("msg-race-wipe")))
            .thenAnswer {
                val wipeDone = CountDownLatch(1)
                Thread {
                    router.clearAllAndWipe()
                    wipeDone.countDown()
                }.start()
                assertTrue(wipeDone.await(3, TimeUnit.SECONDS))
            }
        assertEquals(
            MessageRouter.RouteResult.MESH,
            router.sendPrivate("race-wipe", peerID, "peer", "msg-race-wipe")
        )
        assertEquals(0, router.pendingMessageCount())
    }

    @Test
    fun `offline contact conversation cancellation matches deterministic 16-hex mesh bucket live and deferred`() {
        val offlineKey = ByteArray(32) { 0x55 }
        val offlineMeshPeerID = ContactIdentityResolver.peerIdForNoiseKey(offlineKey)
        val offlineContactID = ContactIdentityResolver.contactConversationIdForNoiseKey(offlineKey)

        // Peer is completely offline and unknown to mesh/ContactDirectory; message is queued under 16-hex peer ID.
        whenever(mesh.getPeerInfo(offlineMeshPeerID)).thenReturn(null)
        whenever(mesh.hasEstablishedSession(offlineMeshPeerID)).thenReturn(false)

        assertEquals(
            MessageRouter.RouteResult.QUEUED,
            router.sendPrivate("queued-mesh", offlineMeshPeerID, "offline", "msg-offline-1")
        )
        assertEquals(1, router.pendingMessageCount())

        // Cancelling via offline contact_<fp> MUST match and remove the 16-hex mesh bucket.
        assertEquals(1, router.cancelOutboxFor(offlineContactID))
        assertEquals(0, router.pendingMessageCount())

        // Now verify deferred Keystore recovery: 16-hex bucket persisted on disk, cancelled via contact_<fp> while locked.
        val backingCipher = InMemoryConversationStorageCipher()
        var locked = false
        val lockableCipher = object : ConversationStorageCipher {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                if (locked) throw KeyStoreException("Keystore locked")
                return backingCipher.encrypt(plaintext, associatedData)
            }

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                if (locked) throw KeyStoreException("Keystore locked")
                return backingCipher.decrypt(envelope, associatedData)
            }

            override fun destroyKey() = backingCipher.destroyKey()
        }
        val deferredFile = File(tempFolder.root, "message_outbox/outbox-offline-16hex.sealed")
        assertTrue(
            MessageOutboxStore(deferredFile, lockableCipher).save(
                listOf(PersistedOutboxEntry(offlineMeshPeerID, "persisted-16hex", "offline", "msg-def-1", fakeTime))
            )
        )

        locked = true
        MessageRouter.resetForTesting()
        MessageRouter.defaultClock = { fakeTime }
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(deferredFile, lockableCipher) }
        val deferredRouter = MessageRouter.getInstance(context, mesh)
        deferredRouter.clock = { fakeTime }
        deferredRouter.flushPersistenceForTesting()

        deferredRouter.cancelOutboxFor(offlineContactID)

        locked = false
        fakeTime += AppConstants.Router.HANDSHAKE_RETRY_BACKOFF_MS[0]
        deferredRouter.tickOutbox(fakeTime)
        deferredRouter.flushPersistenceForTesting()

        assertEquals(0, deferredRouter.pendingMessageCount())
        val reloaded = MessageOutboxStore(deferredFile, lockableCipher).load() as MessageOutboxStore.LoadResult.Data
        assertTrue(reloaded.entries.isEmpty())
    }

    @Test
    fun `mesh to Nostr failover updates delivery status from Sending to Sent`() {
        val nostrTransport = mock<NostrTransport>()
        setupMutualFavoriteWithNostr(noiseKey, peerID, "peer")
        val failoverRouter = createRouterWithMocks(nostrTransport = nostrTransport, nostrReady = { true })

        val msg = BitchatMessage(
            id = "msg-failover",
            sender = "me",
            content = "mesh then nostr",
            timestamp = Date(fakeTime),
            isPrivate = true,
            senderPeerID = myPeerID,
            deliveryStatus = DeliveryStatus.Sending
        )
        AppStateStore.addPrivateMessage(peerID, msg, forceRead = true)

        // First attempt goes over mesh -> status stays Sending until ACK or Nostr failover.
        peerReady()
        assertEquals(
            MessageRouter.RouteResult.MESH,
            failoverRouter.sendPrivate("mesh then nostr", peerID, "peer", "msg-failover")
        )
        verify(mesh, times(1)).sendPrivateMessage("mesh then nostr", peerID, "peer", "msg-failover")
        verify(nostrTransport, never()).sendPrivateMessage(any(), any(), any(), any())
        assertEquals(
            DeliveryStatus.Sending,
            AppStateStore.privateMessages.value.values.flatten().first { it.id == "msg-failover" }.deliveryStatus
        )

        // Mesh drops; once mesh backoff elapses, tickOutbox fails over to Nostr and marks Sent.
        peerOffline()
        fakeTime += AppConstants.Router.OUTBOX_RETRY_BACKOFF_MS[0]
        failoverRouter.tickOutbox(fakeTime)

        verify(nostrTransport, times(1)).sendPrivateMessage(
            eq("mesh then nostr"),
            any(),
            eq("peer"),
            eq("msg-failover")
        )
        assertEquals(
            DeliveryStatus.Sent,
            AppStateStore.privateMessages.value.values.flatten().first { it.id == "msg-failover" }.deliveryStatus
        )
    }

    @Test
    fun `BLE handshake retries proceed during Nostr backoff when peer is connected without session`() {
        val nostrTransport = mock<NostrTransport>()
        setupMutualFavoriteWithNostr(noiseKey, peerID, "peer")
        val dualRouter = createRouterWithMocks(nostrTransport = nostrTransport, nostrReady = { true })

        // Initially offline on mesh -> sends over Nostr (attempt 1, long 120s Nostr backoff).
        peerOffline()
        assertEquals(
            MessageRouter.RouteResult.NOSTR,
            dualRouter.sendPrivate("hello dual", peerID, "peer", "msg-dual")
        )
        verify(nostrTransport, times(1)).sendPrivateMessage(eq("hello dual"), any(), eq("peer"), eq("msg-dual"))

        // 10 seconds later: past 5s mesh retry backoff, still well inside 120s Nostr backoff.
        // Peer appears over BLE without an established Noise session: tickOutbox MUST kick handshake!
        peerConnectedNoSession()
        fakeTime += AppConstants.Router.OUTBOX_RETRY_BACKOFF_MS[0] + 1_000L
        dualRouter.tickOutbox(fakeTime)

        verify(mesh, times(1)).initiateNoiseHandshake(peerID)
        // Still only 1 Nostr attempt since Nostr backoff has not elapsed.
        verify(nostrTransport, times(1)).sendPrivateMessage(eq("hello dual"), any(), eq("peer"), eq("msg-dual"))
    }

    @Test
    fun `resetForTesting unregisters favoriteListener from FavoritesPersistenceService`() {
        setupMutualFavoriteWithNostr(noiseKey, peerID, "peer")
        val firstMesh = mock<MeshService>()
        whenever(firstMesh.myPeerID).thenReturn(myPeerID)
        whenever(firstMesh.getPeerNicknames()).thenReturn(mapOf(peerID to "peer"))
        whenever(firstMesh.getPeerInfo(peerID)).thenReturn(peerInfo(peerID, isConnected = false, key = noiseKey))
        whenever(firstMesh.hasEstablishedSession(peerID)).thenReturn(false)

        MessageRouter.resetForTesting()
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, cipher) }
        val firstRouter = MessageRouter.getInstance(context, firstMesh)
        assertEquals(
            MessageRouter.RouteResult.QUEUED,
            firstRouter.sendPrivate("queued-before-reset", peerID, "peer", "msg-reset")
        )

        // Reset router and make firstMesh ready: if favoriteListener leaked, updating favorite would flush firstRouter!
        MessageRouter.resetForTesting()
        whenever(firstMesh.getPeerInfo(peerID)).thenReturn(peerInfo(peerID, isConnected = true, key = noiseKey))
        whenever(firstMesh.hasEstablishedSession(peerID)).thenReturn(true)

        FavoritesPersistenceService.shared.updateFavoriteStatus(noiseKey, "peer", true)
        verify(firstMesh, never()).sendPrivateMessage(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `router executes transport and expiry side effects outside monitor preventing AB-BA deadlock`() {
        val noiseLock = Any()
        val handshakeEntered = CountDownLatch(1)
        val allowHandshakeFinish = CountDownLatch(1)
        val thread2AcquiredNoiseLock = CountDownLatch(1)
        val heldLockDuringHandshake = AtomicBoolean(true)
        val heldLockDuringSend = AtomicBoolean(true)
        val heldLockDuringExpiry = AtomicBoolean(true)

        val concurrentMesh = mock<MeshService>()
        whenever(concurrentMesh.myPeerID).thenReturn(myPeerID)
        whenever(concurrentMesh.getPeerNicknames()).thenReturn(mapOf(peerID to "peer"))
        whenever(concurrentMesh.getPeerInfo(peerID)).thenReturn(peerInfo(peerID, isConnected = true, key = noiseKey))
        whenever(concurrentMesh.hasEstablishedSession(peerID)).thenReturn(false)

        MessageRouter.resetForTesting()
        MessageRouter.defaultClock = { fakeTime }
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, cipher) }
        ContactDirectory.initialize(context) { concurrentMesh }
        val concurrentRouter = MessageRouter.getInstance(context, concurrentMesh)
        concurrentRouter.clock = { fakeTime }
        concurrentRouter.onMessageExpired = {
            heldLockDuringExpiry.set(Thread.holdsLock(concurrentRouter))
        }

        whenever(concurrentMesh.initiateNoiseHandshake(any())).thenAnswer {
            heldLockDuringHandshake.set(Thread.holdsLock(concurrentRouter))
            handshakeEntered.countDown()
            assertTrue(allowHandshakeFinish.await(2, TimeUnit.SECONDS))
            synchronized(noiseLock) {
                // Acquires NoiseSessionManager-side lock after MessageRouter released its monitor.
            }
            Unit
        }
        whenever(concurrentMesh.sendPrivateMessage(any(), any(), any(), anyOrNull())).thenAnswer {
            heldLockDuringSend.set(Thread.holdsLock(concurrentRouter))
            Unit
        }

        // Queue offline first so sendPrivate does not kick handshake yet.
        whenever(concurrentMesh.getPeerInfo(peerID)).thenReturn(peerInfo(peerID, isConnected = false, key = noiseKey))
        assertEquals(
            MessageRouter.RouteResult.QUEUED,
            concurrentRouter.sendPrivate("deadlock-check", peerID, "peer", "msg-dl")
        )
        // Now peer connects without session.
        whenever(concurrentMesh.getPeerInfo(peerID)).thenReturn(peerInfo(peerID, isConnected = true, key = noiseKey))

        // Thread 1 kicks handshake via tickOutbox() (MessageRouter -> NoiseSessionManager direction).
        val t1Error = mutableListOf<Throwable>()
        val t1 = Thread {
            try {
                concurrentRouter.tickOutbox(fakeTime)
            } catch (t: Throwable) {
                t1Error += t
            }
        }
        // Thread 2 holds noiseLock and calls onSessionEstablished() (NoiseSessionManager -> MessageRouter direction).
        val t2Error = mutableListOf<Throwable>()
        val t2 = Thread {
            try {
                assertTrue(handshakeEntered.await(2, TimeUnit.SECONDS))
                synchronized(noiseLock) {
                    thread2AcquiredNoiseLock.countDown()
                    whenever(concurrentMesh.hasEstablishedSession(peerID)).thenReturn(true)
                    concurrentRouter.onSessionEstablished(peerID)
                }
            } catch (t: Throwable) {
                t2Error += t
            }
        }

        t1.start()
        t2.start()
        assertTrue("Thread 2 must enter noiseLock", thread2AcquiredNoiseLock.await(2, TimeUnit.SECONDS))
        allowHandshakeFinish.countDown()
        t1.join(3_000L)
        t2.join(3_000L)

        assertFalse("Thread 1 deadlocked", t1.isAlive)
        assertFalse("Thread 2 deadlocked", t2.isAlive)
        assertTrue("Unexpected error in Thread 1: $t1Error", t1Error.isEmpty())
        assertTrue("Unexpected error in Thread 2: $t2Error", t2Error.isEmpty())
        assertFalse("initiateNoiseHandshake must run outside router monitor", heldLockDuringHandshake.get())
        assertFalse("sendPrivateMessage must run outside router monitor", heldLockDuringSend.get())

        // Also verify onMessageExpired runs outside router monitor during expiration.
        fakeTime += AppConstants.Router.OUTBOX_MESSAGE_TTL_MS + 1_000L
        concurrentRouter.tickOutbox(fakeTime)
        assertFalse("onMessageExpired must run outside router monitor", heldLockDuringExpiry.get())
    }

    @Test
    fun `deferred recovery does not resurrect concurrently flushed StandardNip17Plaintext or AccountBitChat entries`() {
        val deferredFile = File(tempFolder.root, "message_outbox/outbox-concurrent-flush.sealed")
        val backingCipher = InMemoryConversationStorageCipher()
        val locked = AtomicBoolean(false)
        val pauseReconcileEncrypt = AtomicBoolean(false)
        val reconcileEntered = CountDownLatch(1)
        val releaseReconcile = CountDownLatch(1)
        val blockingCipher = object : ConversationStorageCipher {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                if (locked.get()) throw KeyStoreException("Keystore locked")
                if (pauseReconcileEncrypt.compareAndSet(true, false)) {
                    reconcileEntered.countDown()
                    assertTrue(releaseReconcile.await(5, TimeUnit.SECONDS))
                }
                return backingCipher.encrypt(plaintext, associatedData)
            }

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                if (locked.get()) throw KeyStoreException("Keystore locked")
                return backingCipher.decrypt(envelope, associatedData)
            }

            override fun destroyKey() = backingCipher.destroyKey()
        }

        // Seed durable disk with one pending mesh message that should be recovered.
        val durableEntry = PersistedOutboxEntry(peerB, "durable-msg", "peerB", "msg-durable", fakeTime)
        assertTrue(MessageOutboxStore(deferredFile, blockingCipher).save(listOf(durableEntry)))

        // Setup one StandardNip17Plaintext peer and one AccountBitChat peer.
        val nip17Identity = NostrIdentity.generate()
        val nip17Alias = "nostr_${nip17Identity.publicKeyHex.take(16)}"
        NostrPeerInteropStore.shared.recordAccountDmAlias(nip17Alias, nip17Identity.publicKeyHex)
        NostrPeerInteropStore.shared.recordMode(
            NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT,
            nip17Identity.publicKeyHex
        )

        val accountIdentity = NostrIdentity.generate()
        val accountAlias = "nostr_${accountIdentity.publicKeyHex.take(16)}"
        NostrPeerInteropStore.shared.recordAccountDmAlias(accountAlias, accountIdentity.publicKeyHex)
        NostrPeerInteropStore.shared.recordMode(
            NostrPeerWireMode.BITCHAT_NIP44_V2,
            accountIdentity.publicKeyHex
        )

        // Restart while Keystore is locked -> deferred mode.
        locked.set(true)
        var nostrOnline = false
        val nostrTransport = mock<NostrTransport>()
        MessageRouter.resetForTesting()
        MessageRouter.defaultClock = { fakeTime }
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(deferredFile, blockingCipher) }
        MessageRouter.nostrTransportFactory = { nostrTransport }
        MessageRouter.nostrReadyProvider = { nostrOnline }
        val deferredRouter = MessageRouter.getInstance(context, mesh)
        deferredRouter.clock = { fakeTime }
        deferredRouter.flushPersistenceForTesting()

        // Queue one plain NIP-17 DM and one AccountBitChat DM while Nostr is offline and load is deferred.
        assertEquals(
            MessageRouter.RouteResult.QUEUED,
            deferredRouter.sendPrivate("plain-nip17", nip17Alias, "nip17", "msg-nip17")
        )
        assertEquals(
            MessageRouter.RouteResult.QUEUED,
            deferredRouter.sendPrivate("account-bitchat", accountAlias, "acct", "msg-acct")
        )
        deferredRouter.flushPersistenceForTesting()

        // Unlock Keystore and start deferred reconciliation, pausing inside encrypt while snapshot holds [msg-nip17, msg-acct].
        locked.set(false)
        pauseReconcileEncrypt.set(true)
        fakeTime += AppConstants.Router.HANDSHAKE_RETRY_BACKOFF_MS.last()
        deferredRouter.tickOutbox(fakeTime)
        assertTrue("Expected reconcile to enter encrypt", reconcileEntered.await(5, TimeUnit.SECONDS))

        // While saveAndReconcile is mid-I/O, Nostr connects and flushes both fire-and-forget messages!
        nostrOnline = true
        deferredRouter.onNostrConnected()
        verify(nostrTransport, times(1)).sendAccountDirectMessage("plain-nip17", nip17Identity.publicKeyHex, "msg-nip17")
        verify(nostrTransport, times(1)).sendAccountDirectMessage("account-bitchat", accountIdentity.publicKeyHex, "msg-acct")

        // Let reconcile and the follow-up save finish.
        releaseReconcile.countDown()
        deferredRouter.flushPersistenceForTesting()

        // Only the durable entry must be in memory and on disk; neither flushed message may resurrect!
        assertEquals(1, deferredRouter.pendingMessageCount())
        val reloaded = MessageOutboxStore(deferredFile, backingCipher).load() as MessageOutboxStore.LoadResult.Data
        assertEquals(listOf("msg-durable"), reloaded.entries.map { it.messageID })
    }

    @Test
    fun `deferred recovery does not resurrect concurrently cap-evicted entries`() {
        val deferredFile = File(tempFolder.root, "message_outbox/outbox-concurrent-evict.sealed")
        val backingCipher = InMemoryConversationStorageCipher()
        val locked = AtomicBoolean(false)
        val pauseReconcileEncrypt = AtomicBoolean(false)
        val reconcileEntered = CountDownLatch(1)
        val releaseReconcile = CountDownLatch(1)
        val blockingCipher = object : ConversationStorageCipher {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                if (locked.get()) throw KeyStoreException("Keystore locked")
                if (pauseReconcileEncrypt.compareAndSet(true, false)) {
                    reconcileEntered.countDown()
                    assertTrue(releaseReconcile.await(5, TimeUnit.SECONDS))
                }
                return backingCipher.encrypt(plaintext, associatedData)
            }

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                if (locked.get()) throw KeyStoreException("Keystore locked")
                return backingCipher.decrypt(envelope, associatedData)
            }

            override fun destroyKey() = backingCipher.destroyKey()
        }

        // Seed durable disk with one message for peerB.
        val durableEntry = PersistedOutboxEntry(peerB, "durable-b", "peerB", "msg-durable-b", fakeTime)
        assertTrue(MessageOutboxStore(deferredFile, blockingCipher).save(listOf(durableEntry)))

        locked.set(true)
        MessageRouter.resetForTesting()
        MessageRouter.defaultClock = { fakeTime }
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(deferredFile, blockingCipher) }
        val deferredRouter = MessageRouter.getInstance(context, mesh)
        deferredRouter.clock = { fakeTime }
        deferredRouter.flushPersistenceForTesting()

        // Fill peerID's outbox to exact per-peer cap while deferred.
        peerOffline()
        repeat(AppConstants.Router.OUTBOX_MAX_PER_PEER) { idx ->
            assertEquals(
                MessageRouter.RouteResult.QUEUED,
                deferredRouter.sendPrivate("cap-$idx", peerID, "peer", "msg-cap-$idx")
            )
        }
        deferredRouter.flushPersistenceForTesting()

        // Unlock and start deferred reconciliation (snapshot contains msg-cap-0..msg-cap-99).
        locked.set(false)
        pauseReconcileEncrypt.set(true)
        fakeTime += AppConstants.Router.HANDSHAKE_RETRY_BACKOFF_MS.last()
        deferredRouter.tickOutbox(fakeTime)
        assertTrue("Expected reconcile to enter encrypt", reconcileEntered.await(5, TimeUnit.SECONDS))

        // Concurrently enqueue one more message for peerID, evicting msg-cap-0!
        assertEquals(
            MessageRouter.RouteResult.QUEUED,
            deferredRouter.sendPrivate("cap-100", peerID, "peer", "msg-cap-100")
        )

        releaseReconcile.countDown()
        deferredRouter.flushPersistenceForTesting()

        // msg-cap-0 must NOT be resurrected in memory or on disk; durable peerB + cap-1..cap-100 survive.
        val reloaded = MessageOutboxStore(deferredFile, backingCipher).load() as MessageOutboxStore.LoadResult.Data
        val persistedIds = reloaded.entries.map { it.messageID }.toSet()
        assertFalse("Evicted msg-cap-0 must not resurrect", "msg-cap-0" in persistedIds)
        assertTrue("Newest msg-cap-100 must persist", "msg-cap-100" in persistedIds)
        assertTrue("Durable peerB entry must be recovered", "msg-durable-b" in persistedIds)
        assertEquals(AppConstants.Router.OUTBOX_MAX_PER_PEER + 1, deferredRouter.pendingMessageCount())
    }

    @Test
    fun `cancelOutboxFor during multi-message Nostr flush invalidates remaining collected send effects`() {
        val nostrTransport: NostrTransport = mock()
        var nostrOnline = false
        setupMutualFavoriteWithNostr(noiseKey, peerID, "peer")
        peerOffline()

        val testRouter = createRouterWithMocks(nostrTransport) { nostrOnline }
        val sentIds = mutableListOf<String>()
        whenever(nostrTransport.sendPrivateMessage(any(), any(), any(), any())).thenAnswer { inv ->
            val msgId = inv.getArgument<String>(3)
            sentIds.add(msgId)
            if (msgId == "msg-nostr-1") {
                // User blocks the peer while the multi-message flush is already outside the monitor.
                testRouter.cancelOutboxFor(peerID)
            }
            Unit
        }

        assertEquals(MessageRouter.RouteResult.QUEUED, testRouter.sendPrivate("m1", peerID, "peer", "msg-nostr-1"))
        assertEquals(MessageRouter.RouteResult.QUEUED, testRouter.sendPrivate("m2", peerID, "peer", "msg-nostr-2"))
        assertEquals(MessageRouter.RouteResult.QUEUED, testRouter.sendPrivate("m3", peerID, "peer", "msg-nostr-3"))
        assertEquals(3, testRouter.pendingMessageCount())

        nostrOnline = true
        testRouter.onNostrConnected()

        assertEquals(
            "Only the in-flight first message may be dispatched; remaining collected effects must be cancelled",
            listOf("msg-nostr-1"),
            sentIds
        )
        assertEquals(0, testRouter.pendingMessageCount())
    }

    @Test
    fun `cancelOutboxFor during multi-message account DM flush invalidates remaining one-shot Nostr sends`() {
        val nostrTransport: NostrTransport = mock()
        var nostrOnline = false
        val accountPubkey = "ab".repeat(32)
        val accountConvID = "nostr_${accountPubkey.take(16)}"
        NostrPeerInteropStore.shared.recordAccountDmAlias(accountConvID, accountPubkey)
        NostrPeerInteropStore.shared.recordMode(NostrPeerWireMode.BITCHAT_NIP44_V2, accountPubkey)
        val testRouter = createRouterWithMocks(nostrTransport) { nostrOnline }
        val sentIds = mutableListOf<String>()
        whenever(nostrTransport.sendAccountDirectMessage(any(), any(), any())).thenAnswer { inv ->
            val msgId = inv.getArgument<String>(2)
            sentIds.add(msgId)
            if (msgId == "msg-acct-1") {
                // Cancel by raw 64-hex pubkey (like blockBridgedUser / blockPlaceFeedAuthor) after
                // flushOutboxForLocked already removed all one-shot entries from the outbox map.
                testRouter.cancelOutboxFor(accountPubkey)
            }
            Unit
        }

        assertEquals(MessageRouter.RouteResult.QUEUED, testRouter.sendPrivate("a1", accountConvID, "acct", "msg-acct-1"))
        assertEquals(MessageRouter.RouteResult.QUEUED, testRouter.sendPrivate("a2", accountConvID, "acct", "msg-acct-2"))
        assertEquals(MessageRouter.RouteResult.QUEUED, testRouter.sendPrivate("a3", accountConvID, "acct", "msg-acct-3"))

        nostrOnline = true
        testRouter.onNostrConnected()

        assertEquals(
            "One-shot account DM send effects must be invalidated by cancellation revision",
            listOf("msg-acct-1"),
            sentIds
        )
        assertEquals(0, testRouter.pendingMessageCount())
    }

    @Test
    fun `cancelOutboxFor during multi-message mesh flush invalidates remaining collected sends`() {
        peerOffline()
        assertEquals(MessageRouter.RouteResult.QUEUED, router.sendPrivate("mesh-1", peerID, "peer", "msg-mesh-1"))
        assertEquals(MessageRouter.RouteResult.QUEUED, router.sendPrivate("mesh-2", peerID, "peer", "msg-mesh-2"))
        assertEquals(MessageRouter.RouteResult.QUEUED, router.sendPrivate("mesh-3", peerID, "peer", "msg-mesh-3"))

        val sentIds = mutableListOf<String>()
        whenever(mesh.sendPrivateMessage(any(), any(), any(), anyOrNull())).thenAnswer { inv ->
            val msgId = inv.getArgument<String?>(3)
            if (msgId != null) sentIds.add(msgId)
            if (msgId == "msg-mesh-1") {
                router.cancelOutboxFor(peerID)
            }
            Unit
        }

        peerReady()
        router.onSessionEstablished(peerID)

        assertEquals(listOf("msg-mesh-1"), sentIds)
        assertEquals(0, router.pendingMessageCount())
    }

    @Test
    fun `concurrent blocklist update mid-flush stops remaining Nostr sends even before cancelOutboxFor`() {
        val nostrTransport: NostrTransport = mock()
        var nostrOnline = false
        var peerBlocked = false
        val accountPubkey = "cd".repeat(32)
        val accountConvID = "nostr_${accountPubkey.take(16)}"
        NostrPeerInteropStore.shared.recordAccountDmAlias(accountConvID, accountPubkey)
        NostrPeerInteropStore.shared.recordMode(NostrPeerWireMode.BITCHAT_NIP44_V2, accountPubkey)
        val testRouter = createRouterWithMocks(nostrTransport) { nostrOnline }
        MessageRouter.blockedPeerChecker = { _, target, _ ->
            peerBlocked && (target.equals(accountConvID, ignoreCase = true) || target.equals(accountPubkey, ignoreCase = true))
        }

        val sentIds = mutableListOf<String>()
        whenever(nostrTransport.sendAccountDirectMessage(any(), any(), any())).thenAnswer { inv ->
            val msgId = inv.getArgument<String>(2)
            sentIds.add(msgId)
            if (msgId == "msg-blk-1") {
                peerBlocked = true
            }
            Unit
        }

        assertEquals(MessageRouter.RouteResult.QUEUED, testRouter.sendPrivate("b1", accountConvID, "acct", "msg-blk-1"))
        assertEquals(MessageRouter.RouteResult.QUEUED, testRouter.sendPrivate("b2", accountConvID, "acct", "msg-blk-2"))

        nostrOnline = true
        testRouter.onNostrConnected()

        assertEquals(listOf("msg-blk-1"), sentIds)
    }

    @Test
    fun `cancelOutboxFor peer A mid-flush preserves peer B sends in same multi-peer batch`() {
        val nostrTransport: NostrTransport = mock()
        var nostrOnline = false
        val pubA = "11".repeat(32)
        val pubB = "22".repeat(32)
        val convA = "nostr_${pubA.take(16)}"
        val convB = "nostr_${pubB.take(16)}"
        NostrPeerInteropStore.shared.recordAccountDmAlias(convA, pubA)
        NostrPeerInteropStore.shared.recordMode(NostrPeerWireMode.BITCHAT_NIP44_V2, pubA)
        NostrPeerInteropStore.shared.recordAccountDmAlias(convB, pubB)
        NostrPeerInteropStore.shared.recordMode(NostrPeerWireMode.BITCHAT_NIP44_V2, pubB)

        val testRouter = createRouterWithMocks(nostrTransport) { nostrOnline }
        val sentIds = mutableListOf<String>()
        whenever(nostrTransport.sendAccountDirectMessage(any(), any(), any())).thenAnswer { inv ->
            val msgId = inv.getArgument<String>(2)
            sentIds.add(msgId)
            if (msgId == "msg-a-1") {
                testRouter.cancelOutboxFor(convA)
            }
            Unit
        }

        assertEquals(MessageRouter.RouteResult.QUEUED, testRouter.sendPrivate("a1", convA, "a", "msg-a-1"))
        assertEquals(MessageRouter.RouteResult.QUEUED, testRouter.sendPrivate("a2", convA, "a", "msg-a-2"))
        assertEquals(MessageRouter.RouteResult.QUEUED, testRouter.sendPrivate("b1", convB, "b", "msg-b-1"))

        nostrOnline = true
        testRouter.onNostrConnected()

        assertTrue("Peer A's first in-flight message ran", "msg-a-1" in sentIds)
        assertFalse("Peer A's second message must be cancelled", "msg-a-2" in sentIds)
        assertTrue("Peer B's unrelated message must still be dispatched", "msg-b-1" in sentIds)
    }

    @Test
    fun `clearAllAndWipe mid-flush invalidates remaining collected send effects`() {
        val nostrTransport: NostrTransport = mock()
        var nostrOnline = false
        val accountPubkey = "ef".repeat(32)
        val accountConvID = "nostr_${accountPubkey.take(16)}"
        NostrPeerInteropStore.shared.recordAccountDmAlias(accountConvID, accountPubkey)
        NostrPeerInteropStore.shared.recordMode(NostrPeerWireMode.BITCHAT_NIP44_V2, accountPubkey)
        val testRouter = createRouterWithMocks(nostrTransport) { nostrOnline }
        val sentIds = mutableListOf<String>()
        whenever(nostrTransport.sendAccountDirectMessage(any(), any(), any())).thenAnswer { inv ->
            val msgId = inv.getArgument<String>(2)
            sentIds.add(msgId)
            if (msgId == "msg-wipe-1") {
                testRouter.clearAllAndWipe()
            }
            Unit
        }

        assertEquals(MessageRouter.RouteResult.QUEUED, testRouter.sendPrivate("w1", accountConvID, "acct", "msg-wipe-1"))
        assertEquals(MessageRouter.RouteResult.QUEUED, testRouter.sendPrivate("w2", accountConvID, "acct", "msg-wipe-2"))

        nostrOnline = true
        testRouter.onNostrConnected()

        assertEquals(listOf("msg-wipe-1"), sentIds)
        assertEquals(0, testRouter.pendingMessageCount())
    }

    /** The composer's reach disc mirrors this decision in `personReach`. */
    @Test
    fun `connected mutual favorite goes over Nostr until the mesh session is established`() {
        val nostrTransport = mock<NostrTransport>()
        setupMutualFavoriteWithNostr(noiseKey, peerID, "peer")
        var nostrOnline = true
        val testRouter = createRouterWithMocks(nostrTransport = nostrTransport, nostrReady = { nostrOnline })

        peerConnectedNoSession()
        assertEquals(MessageRouter.RouteResult.NOSTR, testRouter.sendPrivate("a", peerID, "peer", "msg-pending"))

        nostrOnline = false
        assertEquals(MessageRouter.RouteResult.QUEUED, testRouter.sendPrivate("b", peerID, "peer", "msg-queued"))

        nostrOnline = true
        peerReady()
        assertEquals(MessageRouter.RouteResult.MESH, testRouter.sendPrivate("c", peerID, "peer", "msg-ready"))
    }

    @Test
    fun `sendOverInternet rejects blocked peer by fingerprint or Nostr pubkey while keeping canReachOverInternet true`() {
        val nostrTransport: NostrTransport = mock()
        val nostrIdentity = setupMutualFavoriteWithNostr(noiseKey, peerID, "offline-fav")
        val contactID = ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey)
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val testRouter = createRouterWithMocks(nostrTransport) { true }
        peerOffline()
        val dataManager = DataManager(context)

        dataManager.addBlockedUser(fingerprint)
        assertTrue(testRouter.canReachOverInternet(peerID))
        assertEquals(InternetSendResult.BLOCKED, testRouter.sendOverInternet("media-ref", peerID, "offline-fav", "media-fp-mesh"))
        assertEquals(InternetSendResult.BLOCKED, testRouter.sendOverInternet("media-ref", contactID, "offline-fav", "media-fp-conv"))
        verify(nostrTransport, never()).sendPrivateMessage(any(), any(), any(), any())
        dataManager.removeBlockedUser(fingerprint)

        dataManager.addGeohashBlockedUser(nostrIdentity.publicKeyHex)
        assertTrue(testRouter.canReachOverInternet(contactID))
        assertEquals(InternetSendResult.BLOCKED, testRouter.sendOverInternet("media-ref", contactID, "offline-fav", "media-nostr-conv"))
        verify(nostrTransport, never()).sendPrivateMessage(any(), any(), any(), any())
        dataManager.removeGeohashBlockedUser(nostrIdentity.publicKeyHex)

        val unreachableKey = ByteArray(32) { 0x55 }
        val unreachableContactID = ContactIdentityResolver.contactConversationIdForNoiseKey(unreachableKey)
        dataManager.addBlockedUser(ContactIdentityResolver.fingerprintHex(unreachableKey))
        assertFalse(testRouter.canReachOverInternet(unreachableContactID))
        assertEquals(InternetSendResult.BLOCKED, testRouter.sendOverInternet("media-ref", unreachableContactID, "stranger", "media-blocked-unreachable"))

        whenever(mesh.getPeerNicknames()).thenAnswer {
            dataManager.addBlockedUser(fingerprint)
            emptyMap<String, String>()
        }
        assertEquals(InternetSendResult.BLOCKED, testRouter.sendOverInternet("media-ref", contactID, "offline-fav", "media-race"))
        verify(nostrTransport, never()).sendPrivateMessage(any(), any(), any(), any())
        whenever(mesh.getPeerNicknames()).thenReturn(mapOf(peerID to "peer", peerB to "peerB"))
        dataManager.removeBlockedUser(fingerprint)

        assertEquals(InternetSendResult.SENT, testRouter.sendOverInternet("media-ref", contactID, "offline-fav", "media-unblocked"))
        verify(nostrTransport).sendPrivateMessage("media-ref", ContactIdentityResolver.noiseKeyHex(noiseKey), "offline-fav", "media-unblocked")
    }

    @Test
    fun `sendOverInternet fails closed when block preferences cannot be read`() {
        val nostrTransport: NostrTransport = mock()
        setupMutualFavoriteWithNostr(noiseKey, peerID, "offline-fav")
        val contactID = ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey)
        val failingContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                if (name == "bitchat_prefs") throw IllegalStateException("prefs unavailable")
                return super.getSharedPreferences(name, mode)
            }
        }
        val testRouter = createRouterWithMocks(nostrTransport, failingContext) { true }
        peerOffline()

        assertTrue(testRouter.isPeerBlockedFailClosed(contactID))
        assertEquals(InternetSendResult.BLOCKED, testRouter.sendOverInternet("media-ref", contactID, "offline-fav", "media-prefs-err"))
        verify(nostrTransport, never()).sendPrivateMessage(any(), any(), any(), any())
    }

    private fun setupMutualFavoriteWithNostr(
        peerNoiseKey: ByteArray,
        meshPeerID: String,
        nickname: String
    ): NostrIdentity {
        val favPrefs = context.getSharedPreferences(
            "favorites-test-${UUID.randomUUID()}",
            Context.MODE_PRIVATE
        )
        FavoritesPersistenceService.initializeForTesting(
            SecureIdentityStateManager(favPrefs, testOnly = true)
        )
        val nostrIdentity = NostrIdentity.generate()
        FavoritesPersistenceService.shared.updateFavoriteStatus(peerNoiseKey, nickname, true)
        FavoritesPersistenceService.shared.updatePeerFavoritedUs(peerNoiseKey, true)
        FavoritesPersistenceService.shared.updateNostrPublicKey(peerNoiseKey, nostrIdentity.npub)
        FavoritesPersistenceService.shared.updateNostrPublicKeyForPeerID(meshPeerID, nostrIdentity.npub)
        return nostrIdentity
    }

    private fun createRouterWithMocks(
        nostrTransport: NostrTransport,
        routerContext: Context = context,
        nostrReady: () -> Boolean
    ): MessageRouter {
        MessageRouter.resetForTesting()
        MessageRouter.defaultClock = { fakeTime }
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, cipher) }
        MessageRouter.nostrTransportFactory = { nostrTransport }
        MessageRouter.nostrReadyProvider = { nostrReady() }
        return MessageRouter.getInstance(routerContext, mesh).also {
            it.clock = { fakeTime }
            it.onMessageExpired = { id -> expired.add(id) }
        }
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
