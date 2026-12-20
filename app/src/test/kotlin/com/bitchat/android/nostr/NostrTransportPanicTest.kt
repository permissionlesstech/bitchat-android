package com.bitchat.android.nostr

import android.os.Build
import com.bitchat.android.model.ReadReceipt
import com.bitchat.android.services.InMemoryConversationStorageCipher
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
}
