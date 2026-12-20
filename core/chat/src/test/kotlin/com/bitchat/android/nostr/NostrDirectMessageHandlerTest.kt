package com.bitchat.android.nostr

import android.os.Build
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.mesh.PeerFingerprintManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.features.media.remote.RemoteMediaFixture
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.remoteMedia
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ConversationRepository
import com.bitchat.android.services.TestMeshStores
import com.bitchat.android.services.InMemoryConversationStorageCipher
import com.bitchat.android.services.SeenMessageStore
import com.bitchat.android.ui.ChatPrivateMessageInbox
import com.bitchat.android.ui.ChatState
import com.bitchat.android.ui.DataManager
import com.bitchat.android.ui.MessageManager
import com.bitchat.android.ui.NoiseSessionDelegate
import com.bitchat.android.ui.NotificationTextUtils
import com.bitchat.android.ui.PrivateChatManager
import com.google.gson.Gson
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class NostrDirectMessageHandlerTest {
    private val gson = Gson()
    private lateinit var scope: CoroutineScope
    private lateinit var conversationRepository: ConversationRepository
    private lateinit var conversationDatabaseName: String
    private lateinit var stores: TestMeshStores

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        conversationDatabaseName = "nostr-dm-${UUID.randomUUID()}.db"
        conversationRepository = ConversationRepository(
            context = RuntimeEnvironment.getApplication(),
            dispatcher = Dispatchers.Unconfined,
            databaseName = conversationDatabaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        stores = TestMeshStores(RuntimeEnvironment.getApplication(), conversationRepository)
    }

    @After
    fun tearDown() {
        conversationRepository.closeForTest()
        RuntimeEnvironment.getApplication()
            .deleteDatabase(conversationDatabaseName)
        scope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `private messages use authenticated rumor time instead of randomized gift wrap time`() {
        val application = RuntimeEnvironment.getApplication()
        val state = ChatState(scope, stores.appStateStore).apply { setNickname("recipient") }
        val dataManager = DataManager(application)
        val messageManager = MessageManager(state, stores.appStateStore, stores.contactDirectory)
        val privateChatManager = PrivateChatManager(
            state = state,
            messageManager = messageManager,
            dataManager = dataManager,
            noiseSessionDelegate = mock<NoiseSessionDelegate>(),
            contactDirectory = stores.contactDirectory,
            appStateStore = stores.appStateStore,
            favorites = Provider { stores.favorites },
            peerFingerprints = PeerFingerprintManager(),
        )
        val seenStore = mock<SeenMessageStore>()
        whenever(seenStore.hasDelivered(any())).thenReturn(true)
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)
        val handler = NostrDirectMessageHandler(
            application = application,
            inbox = ChatPrivateMessageInbox(state, privateChatManager),
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(application, dataManager, scope, NostrIdentityBridge(stores.favorites)) { state.getNicknameValue() },
            dataManager = dataManager,
            nostrTransportProvider = { mock<NostrTransport>() },
            seenStoreProvider = { seenStore },
            geohashAliases = stores.geohashAliases,
            geohashConversations = GeohashConversationRegistry(),
            contactDirectory = stores.contactDirectory,
            favorites = Provider { stores.favorites },
        )
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        val now = (System.currentTimeMillis() / 1000).toInt()
        val firstRumorTime = now - 120
        val secondRumorTime = now - 60
        val firstId = "first-real-time"
        val secondId = "second-real-time"

        val first = privateMessageGiftWrap(
            content = requireNotNull(
                NostrEmbeddedBitChat.encodePMForNostrNoRecipient(
                    content = "first",
                    messageID = firstId
                )
            ),
            sender = sender,
            recipient = recipient,
            rumorCreatedAt = firstRumorTime,
            giftWrapCreatedAt = now - 5
        )
        val second = privateMessageGiftWrap(
            content = requireNotNull(
                NostrEmbeddedBitChat.encodePMForNostrNoRecipient(
                    content = "second",
                    messageID = secondId
                )
            ),
            sender = sender,
            recipient = recipient,
            rumorCreatedAt = secondRumorTime,
            giftWrapCreatedAt = now - 86_400
        )

        handler.onGiftWrap(first, "", recipient)
        waitForMessage(state, firstId)
        handler.onGiftWrap(second, "", recipient)
        waitForMessage(state, secondId)

        val messages = state.getPrivateChatsValue().values.single()
        assertEquals(listOf(firstId, secondId), messages.map { it.id })
        assertEquals(firstRumorTime * 1000L, messages[0].timestamp.time)
        assertEquals(secondRumorTime * 1000L, messages[1].timestamp.time)
    }

    /** The sender is told a message arrived only once the session has kept it. */
    @Test
    fun `a message the inbox does not admit is never acknowledged`() {
        val application = RuntimeEnvironment.getApplication()
        val dataManager = DataManager(application)
        val seenStore = mock<SeenMessageStore>()
        whenever(seenStore.hasDelivered(any())).thenReturn(false)
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)
        val offered = mutableListOf<String>()
        val refusingInbox = object : PrivateMessageInbox {
            override val myNickname = "recipient"
            override val selectedConversationID: String? = null
            override fun contains(conversationID: String, messageID: String) = false
            override suspend fun admit(message: BitchatMessage, suppressUnread: Boolean): Boolean {
                offered += message.id
                return false
            }
        }
        val handler = NostrDirectMessageHandler(
            application = application,
            inbox = refusingInbox,
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(application, dataManager, scope, NostrIdentityBridge(stores.favorites)) { "recipient" },
            dataManager = dataManager,
            nostrTransportProvider = { mock<NostrTransport>() },
            seenStoreProvider = { seenStore },
            geohashAliases = stores.geohashAliases,
            geohashConversations = GeohashConversationRegistry(),
            contactDirectory = stores.contactDirectory,
            favorites = Provider { stores.favorites },
        )
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        val now = (System.currentTimeMillis() / 1000).toInt()
        val messageId = "refused-message"

        handler.onGiftWrap(
            privateMessageGiftWrap(
                content = requireNotNull(
                    NostrEmbeddedBitChat.encodePMForNostrNoRecipient(
                        content = "refused",
                        messageID = messageId
                    )
                ),
                sender = sender,
                recipient = recipient,
                rumorCreatedAt = now - 60,
                giftWrapCreatedAt = now - 5
            ),
            "",
            recipient
        )
        kotlinx.coroutines.runBlocking {
            withTimeout(5_000) { while (messageId !in offered) delay(10) }
        }

        verify(seenStore, never()).markDelivered(messageId)
    }

    @Test
    fun `blocked geohash sender gets no delivery ack`() {
        val application = RuntimeEnvironment.getApplication()
        val state = ChatState(scope, stores.appStateStore).apply { setNickname("recipient") }
        val dataManager = DataManager(application)
        val privateChatManager = PrivateChatManager(
            state = state,
            messageManager = MessageManager(state, stores.appStateStore, stores.contactDirectory),
            dataManager = dataManager,
            noiseSessionDelegate = mock<NoiseSessionDelegate>(),
            contactDirectory = stores.contactDirectory,
            appStateStore = stores.appStateStore,
            favorites = Provider { stores.favorites },
            peerFingerprints = PeerFingerprintManager(),
        )
        val seenStore = mock<SeenMessageStore>()
        val handler = NostrDirectMessageHandler(
            application = application,
            inbox = ChatPrivateMessageInbox(state, privateChatManager),
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(application, dataManager, scope, NostrIdentityBridge(stores.favorites)) { state.getNicknameValue() },
            dataManager = dataManager,
            nostrTransportProvider = { mock<NostrTransport>() },
            seenStoreProvider = { seenStore },
            geohashAliases = stores.geohashAliases,
            geohashConversations = GeohashConversationRegistry(),
            contactDirectory = stores.contactDirectory,
            favorites = Provider { stores.favorites },
        )
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        dataManager.addGeohashBlockedUser(sender.publicKeyHex.lowercase())
        val now = (System.currentTimeMillis() / 1000).toInt()

        val giftWrap = privateMessageGiftWrap(
            content = requireNotNull(
                NostrEmbeddedBitChat.encodePMForNostrNoRecipient(
                    content = "hello",
                    messageID = "blocked-message"
                )
            ),
            sender = sender,
            recipient = recipient,
            rumorCreatedAt = now - 60,
            giftWrapCreatedAt = now - 5
        )

        try {
            handler.onGiftWrap(giftWrap, "zzzzzz", recipient)

            // The handler runs on an unconfined scope and drops a blocked sender before
            // its first suspension, so nothing can still be in flight here.
            assertEquals(emptyList<String>(), state.getPrivateChatsValue().values.flatten().map { it.id })
            verify(seenStore, never()).hasDelivered(any())
            verify(seenStore, never()).markDelivered(any())
        } finally {
            dataManager.removeGeohashBlockedUser(sender.publicKeyHex.lowercase())
        }
    }

    @Test
    fun `group traffic reaches groups only through the account identity`() {
        val application = RuntimeEnvironment.getApplication()
        val state = ChatState(scope, stores.appStateStore).apply { setNickname("recipient") }
        val dataManager = DataManager(application)
        val messages = mutableListOf<List<Byte>>()
        val states = mutableListOf<Triple<NoisePayloadType, List<Byte>, String>>()
        val handler = handlerFor(
            state = state,
            dataManager = dataManager,
            seenStore = mock<SeenMessageStore>(),
            onGroupMessage = { messages += it.toList() },
            onGroupState = { type, payload, sender ->
                states += Triple(type, payload.toList(), sender)
            }
        )
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        val now = (System.currentTimeMillis() / 1000).toInt()
        val peerID = "0011223344556677"
        fun receive(content: String?, geohash: String) = handler.onGiftWrap(
            privateMessageGiftWrap(requireNotNull(content), sender, recipient, now - 60, now - 5),
            geohash,
            recipient
        )
        fun message(value: Byte) = NostrEmbeddedBitChat.encodeGroupMessageForNostr(
            byteArrayOf(value), recipient.publicKeyHex, peerID
        )
        fun invite(value: Byte) = NostrEmbeddedBitChat.encodeGroupStateForNostr(
            NoisePayloadType.GROUP_INVITE, byteArrayOf(value), recipient.publicKeyHex, peerID
        )

        receive(message(1), geohash = "zzzzzz")
        receive(invite(2), geohash = "zzzzzz")
        receive(message(3), geohash = "")
        receive(invite(4), geohash = "")

        assertEquals(listOf(listOf<Byte>(3)), messages)
        assertEquals(
            listOf(
                Triple(NoisePayloadType.GROUP_INVITE, listOf<Byte>(4), sender.publicKeyHex)
            ),
            states
        )
        assertEquals(emptyMap<String, Any>(), state.getPrivateChatsValue())
    }

    @Test
    fun `media reference arrives as a photo that is not loaded yet`() {
        val application = RuntimeEnvironment.getApplication()
        val state = ChatState(scope, stores.appStateStore).apply { setNickname("recipient") }
        val dataManager = DataManager(application)
        val seenStore = mock<SeenMessageStore>()
        whenever(seenStore.hasDelivered(any())).thenReturn(true)
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)
        val handler = handlerFor(
            state = state,
            dataManager = dataManager,
            seenStore = seenStore
        )
        val recipient = NostrIdentity.generate()
        val now = (System.currentTimeMillis() / 1000).toInt()

        handler.onGiftWrap(
            privateMessageGiftWrap(
                content = requireNotNull(
                    NostrEmbeddedBitChat.encodePMForNostrNoRecipient(
                        content = RemoteMediaFixture.MARKER,
                        messageID = "photo"
                    )
                ),
                sender = NostrIdentity.generate(),
                recipient = recipient,
                rumorCreatedAt = now - 60,
                giftWrapCreatedAt = now - 5
            ),
            "",
            recipient
        )
        waitForMessage(state, "photo")

        val message = state.getPrivateChatsValue().values.single().single()
        assertEquals(BitchatMessageType.Image, message.type)
        assertEquals(RemoteMediaFixture.URL, message.remoteMedia?.url)
        // Reactions find it by this ID once the content has become a local path.
        assertEquals("photo", message.wireMessageID)
        assertEquals("📷 sent an image", NotificationTextUtils.buildPrivateMessagePreview(message))
    }

    @Test
    fun `account DM from a known contact shows the contact nickname`() {
        val state = ChatState(scope, stores.appStateStore).apply { setNickname("recipient") }
        val lookedUp = mutableListOf<String>()
        val handler = handlerWithContactNames(state) { conversationID ->
            lookedUp += conversationID
            "Cedar"
        }
        val recipient = NostrIdentity.generate()

        handler.onGiftWrap(textGiftWrap("contact-dm", recipient), "", recipient)
        waitForMessage(state, "contact-dm")

        val message = state.getPrivateChatsValue().values.flatten().single { it.id == "contact-dm" }
        assertEquals("Cedar", message.sender)
        assertEquals(listOf(message.senderPeerID), lookedUp)
    }

    @Test
    fun `geohash DM keeps the geohash name even when a contact name exists`() {
        val state = ChatState(scope, stores.appStateStore).apply { setNickname("recipient") }
        val handler = handlerWithContactNames(state) { "Cedar" }
        val recipient = NostrIdentity.generate()

        handler.onGiftWrap(textGiftWrap("geo-dm", recipient), "zzzzzz", recipient)
        waitForMessage(state, "geo-dm")

        val message = state.getPrivateChatsValue().values.flatten().single { it.id == "geo-dm" }
        assertEquals("anon", message.sender.substringBefore("#"))
    }

    private fun handlerWithContactNames(
        state: ChatState,
        contactName: (String) -> String?
    ): NostrDirectMessageHandler {
        val application = RuntimeEnvironment.getApplication()
        val dataManager = DataManager(application)
        val seenStore = mock<SeenMessageStore>()
        whenever(seenStore.hasDelivered(any())).thenReturn(true)
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)
        return handlerFor(
            state = state,
            dataManager = dataManager,
            seenStore = seenStore,
            contactName = contactName
        )
    }

    /** A handler on this test's stores, as the session builds it. */
    private fun handlerFor(
        state: ChatState,
        dataManager: DataManager,
        seenStore: SeenMessageStore,
        onGroupMessage: (ByteArray) -> Unit = {},
        onGroupState: (NoisePayloadType, ByteArray, String) -> Unit = { _, _, _ -> },
        contactName: ((String) -> String?)? = null,
    ): NostrDirectMessageHandler {
        val application = RuntimeEnvironment.getApplication()
        val privateChatManager = PrivateChatManager(
            state = state,
            messageManager = MessageManager(state, stores.appStateStore, stores.contactDirectory),
            dataManager = dataManager,
            noiseSessionDelegate = mock<NoiseSessionDelegate>(),
            contactDirectory = stores.contactDirectory,
            appStateStore = stores.appStateStore,
            favorites = Provider { stores.favorites },
            peerFingerprints = PeerFingerprintManager(),
        )
        val repo = GeohashRepository(application, dataManager, scope, NostrIdentityBridge(stores.favorites)) {
            state.getNicknameValue()
        }
        fun build(names: ((String) -> String?)?) = if (names == null) {
            NostrDirectMessageHandler(
                application = application,
                inbox = ChatPrivateMessageInbox(state, privateChatManager),
                updateDeliveryStatus = { _, _ -> },
                scope = scope,
                repo = repo,
                dataManager = dataManager,
                nostrTransportProvider = { mock<NostrTransport>() },
                seenStoreProvider = { seenStore },
                geohashAliases = stores.geohashAliases,
                geohashConversations = GeohashConversationRegistry(),
                contactDirectory = stores.contactDirectory,
                favorites = Provider { stores.favorites },
                onGroupMessage = onGroupMessage,
                onGroupState = onGroupState,
            )
        } else {
            NostrDirectMessageHandler(
                application = application,
                inbox = ChatPrivateMessageInbox(state, privateChatManager),
                updateDeliveryStatus = { _, _ -> },
                scope = scope,
                repo = repo,
                dataManager = dataManager,
                nostrTransportProvider = { mock<NostrTransport>() },
                seenStoreProvider = { seenStore },
                geohashAliases = stores.geohashAliases,
                geohashConversations = GeohashConversationRegistry(),
                contactDirectory = stores.contactDirectory,
                favorites = Provider { stores.favorites },
                onGroupMessage = onGroupMessage,
                onGroupState = onGroupState,
                contactNameProvider = names,
            )
        }
        return build(contactName)
    }

    private fun textGiftWrap(messageId: String, recipient: NostrIdentity): NostrEvent {
        val now = (System.currentTimeMillis() / 1000).toInt()
        return privateMessageGiftWrap(
            content = requireNotNull(
                NostrEmbeddedBitChat.encodePMForNostrNoRecipient(
                    content = "hello",
                    messageID = messageId
                )
            ),
            sender = NostrIdentity.generate(),
            recipient = recipient,
            rumorCreatedAt = now - 60,
            giftWrapCreatedAt = now - 5
        )
    }

    private fun waitForMessage(state: ChatState, messageId: String) {
        kotlinx.coroutines.runBlocking {
            withTimeout(5_000) {
                while (state.getPrivateChatsValue().values.flatten().none { it.id == messageId }) {
                    delay(10)
                }
            }
        }
    }

    private fun privateMessageGiftWrap(
        content: String,
        sender: NostrIdentity,
        recipient: NostrIdentity,
        rumorCreatedAt: Int,
        giftWrapCreatedAt: Int
    ): NostrEvent {
        val rumorBase = NostrEvent(
            pubkey = sender.publicKeyHex,
            createdAt = rumorCreatedAt,
            kind = NostrKind.DIRECT_MESSAGE,
            tags = listOf(listOf("p", recipient.publicKeyHex)),
            content = content
        )
        val rumor = rumorBase.copy(id = rumorBase.computeEventIdHex())
        val sealContent = NostrCrypto.encryptNIP44(
            plaintext = gson.toJson(rumor),
            recipientPublicKeyHex = recipient.publicKeyHex,
            senderPrivateKeyHex = sender.privateKeyHex
        )
        val seal = NostrEvent(
            pubkey = sender.publicKeyHex,
            createdAt = giftWrapCreatedAt,
            kind = NostrKind.SEAL,
            tags = emptyList(),
            content = sealContent
        ).sign(sender.privateKeyHex)

        val (wrapPrivateKey, wrapPublicKey) = NostrCrypto.generateKeyPair()
        val giftWrapContent = NostrCrypto.encryptNIP44(
            plaintext = gson.toJson(seal),
            recipientPublicKeyHex = recipient.publicKeyHex,
            senderPrivateKeyHex = wrapPrivateKey
        )
        return NostrEvent(
            pubkey = wrapPublicKey,
            createdAt = giftWrapCreatedAt,
            kind = NostrKind.GIFT_WRAP,
            tags = listOf(listOf("p", recipient.publicKeyHex)),
            content = giftWrapContent
        ).sign(wrapPrivateKey)
    }
}
