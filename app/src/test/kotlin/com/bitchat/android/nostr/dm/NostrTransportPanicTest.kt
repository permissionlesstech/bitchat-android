package com.bitchat.android.nostr.dm

import android.os.Build
import com.bitchat.android.conversations.InMemoryConversationStorageCipher
import com.bitchat.android.model.ReadReceipt
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.asCoroutineDispatcher

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class NostrTransportPanicTest {

    private lateinit var interopFile: File

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        interopFile = File(app.cacheDir, "nostr-panic-interop-${UUID.randomUUID()}.bin")
        NostrPeerInteropStore.shared.resetForTesting(interopFile, InMemoryConversationStorageCipher())
    }

    @After
    fun tearDown() {
        NostrPeerInteropStore.shared.resetForTesting()
        interopFile.delete()
    }

    @Test
    fun `clearForPanic clears lastRumorCreatedAt so post-panic repeats start at fixed clock`() {
        val app = RuntimeEnvironment.getApplication()
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        val fixedNow = 1_700_000_000
        val outbound = mutableListOf<NostrEvent>()
        val noOpResolver = DmRelayListResolver(
            subscribe = { _, _, _, _ -> },
            unsubscribe = {},
            peerInteropStore = NostrPeerInteropStore.shared,
            relayTargetsProvider = { emptyList() }
        )

        val transport = NostrTransport(
            context = app,
            senderPeerID = "1122334455667788",
            peerInteropStore = NostrPeerInteropStore.shared,
            accountIdentityProvider = { sender },
            dmRelayResolverProvider = { noOpResolver },
            accountEventSender = { event, _ -> outbound += event },
            accountInboxEventSender = { _, _ -> },
            nowSeconds = { fixedNow },
            dispatcher = Dispatchers.Unconfined
        )
        NostrPeerInteropStore.shared.recordMode(
            NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT,
            recipient.publicKeyHex
        )

        // Two identical sends within the same second bump the second rumor to fixedNow + 1.
        transport.sendAccountDirectMessage("ping", recipient.publicKeyHex, "m1")
        transport.sendAccountDirectMessage("ping", recipient.publicKeyHex, "m2")

        // Panic clear wipes tracked rumor timestamps and pre-panic peer identity.
        transport.clearForPanic()
        assertEquals("", transport.senderPeerID)

        // Sending the same text again at fixedNow must start fresh at fixedNow (not fixedNow + 2).
        transport.sendAccountDirectMessage("ping", recipient.publicKeyHex, "m3")

        val decrypted = outbound
            .filter { NostrProtocol.isGiftWrapAddressed(it, recipient.publicKeyHex) }
            .map { NostrProtocol.decryptPrivateMessageDetailed(it, recipient)!! }
        assertEquals(listOf(fixedNow, fixedNow + 1, fixedNow), decrypted.map { it.timestamp })
    }

    @Test
    fun `clearForPanic cancels in-flight coroutines and resets read-ack queue state for post-panic sends`() = runTest {
        val app = RuntimeEnvironment.getApplication()
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        val alias = "nostr_${recipient.publicKeyHex.take(16)}"
        val dispatcher = StandardTestDispatcher(testScheduler)
        val outbound = mutableListOf<NostrEvent>()
        val noOpResolver = DmRelayListResolver(
            subscribe = { _, _, _, _ -> },
            unsubscribe = {},
            peerInteropStore = NostrPeerInteropStore.shared,
            relayTargetsProvider = { emptyList() }
        )

        val transport = NostrTransport(
            context = app,
            senderPeerID = "1122334455667788",
            peerInteropStore = NostrPeerInteropStore.shared,
            accountIdentityProvider = { sender },
            dmRelayResolverProvider = { noOpResolver },
            accountEventSender = { event, _ -> outbound += event },
            accountInboxEventSender = { _, _ -> },
            dispatcher = dispatcher
        )
        NostrPeerInteropStore.shared.recordAccountDmAlias(alias, recipient.publicKeyHex)

        // Queue a pre-panic DM and read receipt; both are queued on dispatcher and not yet executed.
        transport.sendAccountDirectMessage("pre-panic", recipient.publicKeyHex, "m-pre")
        transport.sendReadReceipt(
            ReadReceipt(originalMessageID = "pre-msg", readerPeerID = "1122334455667788"),
            alias
        )

        // Panic clear BEFORE dispatcher advances must cancel in-flight jobs and reset isSendingReadAcks.
        transport.clearForPanic()
        advanceUntilIdle()
        assertTrue("Pre-panic in-flight sends must be cancelled", outbound.isEmpty())

        // Post-panic read receipt must still drain cleanly (transportScope still alive and isSendingReadAcks reset).
        transport.senderPeerID = "9988776655443322"
        transport.sendReadReceipt(
            ReadReceipt(originalMessageID = "post-msg", readerPeerID = "9988776655443322"),
            alias
        )
        advanceUntilIdle()
        assertEquals(1, outbound.size)
    }

    @Test
    fun `panicGeneration aborts in-flight non-suspending read ack and prevents follow-up timer clobber`() {
        val app = RuntimeEnvironment.getApplication()
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        val alias = "nostr_${recipient.publicKeyHex.take(16)}"
        val executor = Executors.newFixedThreadPool(2)
        val dispatcher = executor.asCoroutineDispatcher()
        val outbound = CopyOnWriteArrayList<NostrEvent>()
        val prePanicEntered = CountDownLatch(1)
        val releasePrePanic = CountDownLatch(1)
        val postPanicSent = CountDownLatch(1)
        val identityCalls = AtomicInteger(0)
        val noOpResolver = DmRelayListResolver(
            subscribe = { _, _, _, _ -> },
            unsubscribe = {},
            peerInteropStore = NostrPeerInteropStore.shared,
            relayTargetsProvider = { emptyList() }
        )

        val transport = NostrTransport(
            context = app,
            senderPeerID = "1122334455667788",
            peerInteropStore = NostrPeerInteropStore.shared,
            accountIdentityProvider = {
                if (identityCalls.incrementAndGet() == 1) {
                    prePanicEntered.countDown()
                    assertTrue(releasePrePanic.await(5, TimeUnit.SECONDS))
                }
                sender
            },
            dmRelayResolverProvider = { noOpResolver },
            accountEventSender = { event, _ ->
                outbound += event
                postPanicSent.countDown()
            },
            accountInboxEventSender = { _, _ -> },
            dispatcher = dispatcher
        )
        try {
            NostrPeerInteropStore.shared.recordAccountDmAlias(alias, recipient.publicKeyHex)

            // Start a pre-panic read ack; it blocks inside non-suspending accountIdentityProvider.
            transport.sendReadReceipt(
                ReadReceipt(originalMessageID = "pre-msg", readerPeerID = "1122334455667788"),
                alias
            )
            assertTrue("Expected pre-panic read ack to enter worker", prePanicEntered.await(5, TimeUnit.SECONDS))

            // Trigger panic while pre-panic worker is mid-execution (non-suspending!).
            transport.clearForPanic()
            transport.senderPeerID = "9988776655443322"

            // Resume pre-panic worker; panicGeneration mismatch must abort dispatch without emitting anything.
            releasePrePanic.countDown()

            // Enqueue a post-panic read ack; only the post-panic ack may be emitted.
            transport.sendReadReceipt(
                ReadReceipt(originalMessageID = "post-msg", readerPeerID = "9988776655443322"),
                alias
            )
            assertTrue("Expected post-panic read ack to be dispatched", postPanicSent.await(5, TimeUnit.SECONDS))

            // Give any stray pre-panic work a moment to settle and verify exactly 1 event was emitted.
            executor.shutdown()
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
            assertEquals("Only post-panic read ack must be emitted", 1, outbound.size)
        } finally {
            transport.cleanup()
            executor.shutdownNow()
        }
    }
}
