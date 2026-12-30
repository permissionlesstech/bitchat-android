package com.bitchat.android.nostr

import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.NoisePayload
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.services.*
import com.bitchat.android.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class NostrAutomaticReceiptPrivacyRobolectricTest {
    private val mesh = "0123456789abcdef"
    private val a = NostrIdentity.fromPrivateKey("1".padStart(64, '0'))
    private val b = NostrIdentity.fromPrivateKey("2".padStart(64, '0'))
    private val peer = NostrIdentity.fromPrivateKey("3".padStart(64, '0'))
    private val outbound = ArrayDeque<NostrEvent>()
    private val dispatcher = StandardTestDispatcher()
    private lateinit var transport: NostrTransport
    private lateinit var scope: CoroutineScope
    private lateinit var repository: ConversationRepository
    private lateinit var databaseName: String
    private lateinit var interopFile: File
    private lateinit var seenStore: SeenMessageStore
    private lateinit var state: ChatState
    private lateinit var data: DataManager
    private lateinit var handler: NostrDirectMessageHandler
    private val application get() = RuntimeEnvironment.getApplication()

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        scope = CoroutineScope(SupervisorJob() + dispatcher)
        AppStateStore.clear()
        GeohashAliasRegistry.clear()
        GeohashConversationRegistry.clear()
        interopFile = File(application.cacheDir, "receipt-privacy-interop-${UUID.randomUUID()}.bin")
        NostrPeerInteropStore.shared.resetForTesting(interopFile, InMemoryConversationStorageCipher())
        databaseName = "receipt-privacy-${UUID.randomUUID()}.db"
        repository = ConversationRepository(
            context = application,
            dispatcher = dispatcher,
            databaseName = databaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        AppStateStore.setConversationRepositoryForTest(repository)
        seenStore = mock()
        transport = NostrTransport(
            context = application,
            senderPeerID = mesh,
            geohashIdentityProvider = { geohash ->
                check(geohash == "00000") { "unexpected geohash $geohash" }
                a
            },
            accountEventSender = { event, _ -> outbound.addLast(event) },
            accountInboxEventSender = { event, _ -> outbound.addLast(event) },
            geohashEventSender = { event -> outbound.addLast(event) },
            dispatcher = dispatcher
        )
        state = ChatState(scope).apply { setNickname("synthetic recipient") }
        data = DataManager(application)
        val manager = PrivateChatManager(state, MessageManager(state), data, mock<NoiseSessionDelegate>(), EnglishStrings)
        handler = NostrDirectMessageHandler(
            application = application,
            state = state,
            privateChatManager = manager,
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(application, state, data, scope),
            dataManager = data,
            seenStoreProvider = { seenStore },
            nostrTransportProvider = { transport },
            isAppInBackground = { false }
        )
    }

    private fun finishPendingWork() {
        dispatcher.scheduler.advanceUntilIdle()
    }

    @After
    fun teardown() {
        try {
            finishPendingWork()
        } finally {
            scope.cancel()
            transport.cleanup()
            GeohashAliasRegistry.clear()
            GeohashConversationRegistry.clear()
            AppStateStore.clear()
            AppStateStore.setConversationRepositoryForTest(null)
            repository.closeForTest()
            application.deleteDatabase(databaseName)
            interopFile.delete()
            File(interopFile.path + ".tmp").delete()
            Dispatchers.resetMain()
        }
    }

    private fun captured(identity: NostrIdentity): BitchatPacket {
        finishPendingWork()
        assertTrue("no captured outbound Nostr event", outbound.isNotEmpty())
        val event = outbound.removeFirst()
        val opened = requireNotNull(NostrProtocol.decryptPrivateMessage(event, peer))
        assertEquals(identity.publicKeyHex, opened.second)
        return requireNotNull(BitchatPacket.fromBinaryData(Base64.getUrlDecoder().decode(opened.first.removePrefix("bitchat1:"))))
    }

    private fun inbound(identity: NostrIdentity, id: String, blocked: Boolean = false, geohash: String = "00000") {
        if (blocked) data.addGeohashBlockedUser(peer.publicKeyHex)
        val content = requireNotNull(NostrEmbeddedBitChat.encodePMForNostrNoRecipient("synthetic input", id))
        handler.onGiftWrap(NostrProtocol.createPrivateMessage(content, identity.publicKeyHex, peer).single(), geohash, identity)
        finishPendingWork()
    }

    @Test(timeout = 10000)
    fun changingConfiguredMeshIdDoesNotEnterAutomaticReceipts() {
        transport.senderPeerID = "1111111111111111"
        inbound(a, "counter-a")
        val first = captured(a)
        transport.senderPeerID = "2222222222222222"
        inbound(b, "counter-b")
        val second = captured(b)
        assertFalse(first.senderID.contentEquals(second.senderID))
        assertFalse(first.senderID.contentEquals(ByteArray(8) { 0x11 }))
        assertFalse(second.senderID.contentEquals(ByteArray(8) { 0x22 }))
        assertEquals(NoisePayloadType.DELIVERED, NoisePayload.decode(first.payload)?.type)
        assertEquals("counter-a", String(requireNotNull(NoisePayload.decode(first.payload)).data, Charsets.UTF_8))
    }

    @Test(timeout = 10000)
    fun accountInboxReceiptPreservesIdWithRandomHeader() {
        inbound(a, "account-inbox-id", geohash = "")
        val packet = captured(a)
        val payload = requireNotNull(NoisePayload.decode(packet.payload))
        assertEquals(NoisePayloadType.DELIVERED, payload.type)
        assertEquals("account-inbox-id", String(payload.data, Charsets.UTF_8))
        assertFalse(packet.senderID.contentEquals(byteArrayOf(1, 35, 69, 103, -119, -85, -51, -17)))
    }

    @Test(timeout = 10000)
    fun randomHeaderReceiptsPreserveStatusAndConversationInGeohashAndAccountContexts() {
        val observed = mutableListOf<Pair<String, DeliveryStatus>>()
        val receiptHandler = NostrDirectMessageHandler(
            application = application,
            state = state,
            privateChatManager = mock<PrivateChatManager>(),
            updateDeliveryStatus = { id, status -> observed.add(id to status) },
            scope = scope,
            repo = GeohashRepository(application, state, data, scope),
            dataManager = data,
            seenStoreProvider = { seenStore },
            nostrTransportProvider = { transport },
            isAppInBackground = { false }
        )
        val conversation = "nostr_${peer.publicKeyHex.take(16)}"
        for (geohash in listOf("00000", "")) {
            for (type in listOf(NoisePayloadType.DELIVERED, NoisePayloadType.READ_RECEIPT)) {
                val id = "receipt-${type.name}-$geohash"
                val content = requireNotNull(NostrEmbeddedBitChat.encodeAckForNostrNoRecipient(type, id))
                receiptHandler.onGiftWrap(
                    NostrProtocol.createPrivateMessage(content, a.publicKeyHex, peer).single(), geohash, a
                )
                finishPendingWork()
                val (observedId, status) = observed.removeAt(0)
                assertEquals(id, observedId)
                when (type) {
                    NoisePayloadType.DELIVERED -> {
                        assertTrue(status is DeliveryStatus.Delivered)
                        assertEquals(conversation, (status as DeliveryStatus.Delivered).to)
                    }
                    NoisePayloadType.READ_RECEIPT -> {
                        assertTrue(status is DeliveryStatus.Read)
                        assertEquals(conversation, (status as DeliveryStatus.Read).by)
                    }
                    else -> error("unexpected test type")
                }
                assertTrue(observed.isEmpty())
            }
        }
    }

    @Test(timeout = 10000)
    fun openConversationSendsDeliveryAndReadReceiptsWithRandomHeaders() {
        AppStateStore.showPrivateChat("nostr_${peer.publicKeyHex.take(16)}", owner = this)
        inbound(a, "open-conversation-id")
        assertEquals(2, outbound.size)
        val delivered = captured(a)
        val read = captured(a)
        val meshBytes = byteArrayOf(1, 35, 69, 103, -119, -85, -51, -17)
        assertFalse(delivered.senderID.contentEquals(meshBytes))
        assertFalse(read.senderID.contentEquals(meshBytes))
        assertFalse(delivered.senderID.contentEquals(read.senderID))
        val deliveredPayload = requireNotNull(NoisePayload.decode(delivered.payload))
        val readPayload = requireNotNull(NoisePayload.decode(read.payload))
        assertEquals(NoisePayloadType.DELIVERED, deliveredPayload.type)
        assertEquals(NoisePayloadType.READ_RECEIPT, readPayload.type)
        assertEquals("open-conversation-id", String(deliveredPayload.data, Charsets.UTF_8))
        assertEquals("open-conversation-id", String(readPayload.data, Charsets.UTF_8))
        verify(seenStore).markReadLocally("open-conversation-id")
        assertTrue(outbound.isEmpty())
    }

    @Test(timeout = 10000)
    fun blockedSenderProducesNeitherAdmittedMessageNorOutboundReceipt() {
        inbound(a, "blocked-input", blocked = true)
        assertTrue(outbound.isEmpty())
        assertTrue(AppStateStore.privateMessages.value.isEmpty())
    }

    @Test(timeout = 10000)
    fun outgoingGeohashMessageDoesNotEmbedMeshId() {
        transport.sendPrivateMessageGeohash("synthetic outgoing", peer.publicKeyHex, "outgoing-id", "00000")
        val result = captured(a)
        assertFalse(result.senderID.contentEquals(byteArrayOf(1, 35, 69, 103, -119, -85, -51, -17)))
        assertEquals(NoisePayloadType.PRIVATE_MESSAGE, NoisePayload.decode(result.payload)?.type)
    }
}
