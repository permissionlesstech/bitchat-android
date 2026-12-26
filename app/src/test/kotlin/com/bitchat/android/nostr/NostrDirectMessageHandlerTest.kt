package com.bitchat.android.nostr

import com.bitchat.android.ui.EnglishApplication
import com.bitchat.android.ui.EnglishStrings
import android.os.Build
import com.bitchat.android.features.media.remote.RemoteMediaFixture
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.remoteMedia
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ConversationRepository
import com.bitchat.android.services.ConversationStorageCipher
import com.bitchat.android.services.InMemoryConversationStorageCipher
import com.bitchat.android.services.SeenMessageStore
import com.bitchat.android.ui.ChatState
import com.bitchat.android.services.DataManager
import com.bitchat.android.ui.MessageManager
import com.bitchat.android.ui.NoiseSessionDelegate
import com.bitchat.android.service.notifications.NotificationTextUtils
import com.bitchat.android.ui.PrivateChatManager
import com.google.gson.Gson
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

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        AppStateStore.clear()
        conversationDatabaseName = "nostr-dm-${UUID.randomUUID()}.db"
        conversationRepository = ConversationRepository(
            context = RuntimeEnvironment.getApplication(),
            dispatcher = Dispatchers.Unconfined,
            databaseName = conversationDatabaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        AppStateStore.setConversationRepositoryForTest(conversationRepository)
    }

    @After
    fun tearDown() {
        AppStateStore.clear()
        AppStateStore.setConversationRepositoryForTest(null)
        conversationRepository.closeForTest()
        RuntimeEnvironment.getApplication()
            .deleteDatabase(conversationDatabaseName)
        scope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `thirty-hour offline messages retain authenticated rumor time instead of gift wrap time`() {
        val application = RuntimeEnvironment.getApplication()
        val state = ChatState(scope).apply { setNickname("recipient") }
        val dataManager = DataManager(application)
        val messageManager = MessageManager(state)
        val privateChatManager = PrivateChatManager(
            state = state,
            messageManager = messageManager,
            dataManager = dataManager,
            noiseSessionDelegate = mock<NoiseSessionDelegate>(),
            strings = EnglishStrings
        )
        val seenStore = mock<SeenMessageStore>()
        whenever(seenStore.hasDelivered(any())).thenReturn(true)
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)
        val handler = NostrDirectMessageHandler(
            application = application,
            state = state,
            privateChatManager = privateChatManager,
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(application, state, dataManager, scope),
            dataManager = dataManager,
            seenStoreProvider = { seenStore },
            nostrTransportProvider = { mock<NostrTransport>() }
        )
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        val now = (System.currentTimeMillis() / 1000).toInt()
        val firstRumorTime = now - 30 * 60 * 60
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
            giftWrapCreatedAt = firstRumorTime - 22 * 60 * 60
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

    @Test
    fun `blocked geohash sender gets no delivery ack`() {
        val application = RuntimeEnvironment.getApplication()
        val state = ChatState(scope).apply { setNickname("recipient") }
        val dataManager = DataManager(application)
        val privateChatManager = PrivateChatManager(
            state = state,
            messageManager = MessageManager(state),
            dataManager = dataManager,
            noiseSessionDelegate = mock<NoiseSessionDelegate>(),
            strings = EnglishStrings
        )
        val seenStore = mock<SeenMessageStore>()
        val handler = NostrDirectMessageHandler(
            application = application,
            state = state,
            privateChatManager = privateChatManager,
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(application, state, dataManager, scope),
            dataManager = dataManager,
            seenStoreProvider = { seenStore },
            nostrTransportProvider = { mock<NostrTransport>() }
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
        val state = ChatState(scope).apply { setNickname("recipient") }
        val dataManager = DataManager(application)
        val messages = mutableListOf<List<Byte>>()
        val states = mutableListOf<Triple<NoisePayloadType, List<Byte>, String>>()
        val handler = NostrDirectMessageHandler(
            application = application,
            state = state,
            privateChatManager = PrivateChatManager(
                state = state,
                messageManager = MessageManager(state),
                dataManager = dataManager,
                noiseSessionDelegate = mock<NoiseSessionDelegate>(),
                strings = EnglishStrings
            ),
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(application, state, dataManager, scope),
            dataManager = dataManager,
            seenStoreProvider = { mock<SeenMessageStore>() },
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
        val state = ChatState(scope).apply { setNickname("recipient") }
        val dataManager = DataManager(application)
        val seenStore = mock<SeenMessageStore>()
        whenever(seenStore.hasDelivered(any())).thenReturn(true)
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)
        val handler = NostrDirectMessageHandler(
            application = application,
            state = state,
            privateChatManager = PrivateChatManager(
                state = state,
                messageManager = MessageManager(state),
                dataManager = dataManager,
                noiseSessionDelegate = mock<NoiseSessionDelegate>(),
                strings = EnglishStrings
            ),
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(application, state, dataManager, scope),
            dataManager = dataManager,
            seenStoreProvider = { seenStore },
            nostrTransportProvider = { mock<NostrTransport>() }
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
        assertEquals("Sent an image", NotificationTextUtils.buildPrivateMessagePreview(message))
    }

    @Test
    fun `account DM from a known contact shows the contact nickname`() {
        val state = ChatState(scope).apply { setNickname("recipient") }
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
        val state = ChatState(scope).apply { setNickname("recipient") }
        val handler = handlerWithContactNames(state) { "Cedar" }
        val recipient = NostrIdentity.generate()

        handler.onGiftWrap(textGiftWrap("geo-dm", recipient), "zzzzzz", recipient)
        waitForMessage(state, "geo-dm")

        val message = state.getPrivateChatsValue().values.flatten().single { it.id == "geo-dm" }
        assertEquals("anon", message.sender.substringBefore("#"))
    }

    @Test
    fun `duplicate Nostr DM retry re-sends delivery ack without duplicating conversation message`() {
        val application = RuntimeEnvironment.getApplication()
        val state = ChatState(scope).apply { setNickname("recipient") }
        val dataManager = DataManager(application)
        val seenStore = mock<SeenMessageStore>()
        var deliveredInStore = false
        whenever(seenStore.hasDelivered(any())).thenAnswer { deliveredInStore }
        whenever(seenStore.markDelivered(any())).thenAnswer {
            deliveredInStore = true
            Unit
        }
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)

        val ackedMessageIds = mutableListOf<String>()
        val nostrTransport = mock<NostrTransport>()
        whenever(nostrTransport.sendDeliveryAckAccount(any(), any(), any())).thenAnswer { invocation ->
            ackedMessageIds += invocation.getArgument<String>(0)
            Unit
        }
        whenever(nostrTransport.sendDeliveryAckGeohash(any(), any(), any())).thenAnswer { invocation ->
            ackedMessageIds += invocation.getArgument<String>(0)
            Unit
        }
        val handler = NostrDirectMessageHandler(
            application = application,
            state = state,
            privateChatManager = PrivateChatManager(
                state = state,
                messageManager = MessageManager(state),
                dataManager = dataManager,
                noiseSessionDelegate = mock<NoiseSessionDelegate>(),
                strings = EnglishStrings
            ),
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(application, state, dataManager, scope),
            dataManager = dataManager,
            seenStoreProvider = { seenStore },
            nostrTransportProvider = { nostrTransport }
        )

        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        val now = (System.currentTimeMillis() / 1000).toInt()
        val messageId = "retry-dm-id"
        val embedded = requireNotNull(
            NostrEmbeddedBitChat.encodePMForNostrNoRecipient(
                content = "hello again",
                messageID = messageId
            )
        )

        // Initial delivery arrives and sends ACK #1.
        handler.onGiftWrap(
            privateMessageGiftWrap(embedded, sender, recipient, now - 60, now - 5),
            "",
            recipient
        )
        waitForMessage(state, messageId)
        assertEquals(listOf(messageId), ackedMessageIds)
        assertEquals(1, state.getPrivateChatsValue().values.flatten().count { it.id == messageId })

        // Outbox retry (fresh giftWrap ID, same messageID) while message is still in memory:
        // stays idempotent in UI state and re-sends ACK #2.
        handler.onGiftWrap(
            privateMessageGiftWrap(embedded, sender, recipient, now - 50, now - 3),
            "",
            recipient
        )
        assertEquals(listOf(messageId, messageId), ackedMessageIds)
        assertEquals(1, state.getPrivateChatsValue().values.flatten().count { it.id == messageId })

        // Outbox retry after in-memory history is unloaded while seenStore.hasDelivered is true:
        // still re-sends ACK #3 so the sender's outbox can settle.
        state.setPrivateChats(emptyMap())
        handler.onGiftWrap(
            privateMessageGiftWrap(embedded, sender, recipient, now - 40, now - 1),
            "",
            recipient
        )
        assertEquals(listOf(messageId, messageId, messageId), ackedMessageIds)
    }

    @Test
    fun `implausible gift-wrap and rumor timestamps are rejected for both account and geohash DMs`() {
        val application = RuntimeEnvironment.getApplication()
        val state = ChatState(scope).apply { setNickname("recipient") }
        val dataManager = DataManager(application)
        val seenStore = mock<SeenMessageStore>()
        whenever(seenStore.hasDelivered(any())).thenReturn(true)
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)
        val nowSec = 1_750_000_000L
        val handler = NostrDirectMessageHandler(
            application = application,
            state = state,
            privateChatManager = PrivateChatManager(
                state = state,
                messageManager = MessageManager(state),
                dataManager = dataManager,
                noiseSessionDelegate = mock<NoiseSessionDelegate>(),
                strings = EnglishStrings
            ),
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(application, state, dataManager, scope),
            dataManager = dataManager,
            seenStoreProvider = { seenStore },
            nostrTransportProvider = { mock<NostrTransport>() },
            clockSeconds = { nowSec }
        )
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()

        fun wrap(id: String, rumorTs: Int, wrapTs: Int): NostrEvent = privateMessageGiftWrap(
            content = requireNotNull(
                NostrEmbeddedBitChat.encodePMForNostrNoRecipient(
                    content = "body-$id",
                    messageID = id
                )
            ),
            sender = sender,
            recipient = recipient,
            rumorCreatedAt = rumorTs,
            giftWrapCreatedAt = wrapTs
        )

        val now = nowSec.toInt()
        for (geohash in listOf("", "zzzzzz")) {
            val tag = if (geohash.isEmpty()) "acct" else "geo"
            handler.onGiftWrap(wrap("$tag-old-wrap", now - 60, now - 346_501), geohash, recipient)
            handler.onGiftWrap(wrap("$tag-future-wrap", now - 60, now + 1_801), geohash, recipient)
            handler.onGiftWrap(wrap("$tag-old-rumor", now - 173_701, now - 60), geohash, recipient)
            handler.onGiftWrap(wrap("$tag-future-rumor", now + 901, now - 60), geohash, recipient)
        }

        assertEquals(
            emptyList<String>(),
            state.getPrivateChatsValue().values.flatten().map { it.id }
        )

        // Boundary-valid geohash DM is accepted
        handler.onGiftWrap(wrap("geo-valid", now - 173_700, now - 346_500), "zzzzzz", recipient)
        waitForMessage(state, "geo-valid")
        assertEquals(
            listOf("geo-valid"),
            state.getPrivateChatsValue().values.flatten().map { it.id }
        )
    }

    @Test
    fun `decryptPrivateMessageDetailed rejects fractional or string rumor created_at`() {
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        val now = 1_750_000_000

        fun wrapWithRawRumorJson(rumorJson: String): NostrEvent {
            val sealContent = NostrCrypto.encryptLegacyBitChatEnvelope(
                plaintext = rumorJson,
                recipientPublicKeyHex = recipient.publicKeyHex,
                senderPrivateKeyHex = sender.privateKeyHex
            )
            val seal = NostrEvent(
                pubkey = sender.publicKeyHex,
                createdAt = now - 10,
                kind = NostrKind.SEAL,
                tags = emptyList(),
                content = sealContent
            ).sign(sender.privateKeyHex)
            val (wrapPriv, wrapPub) = NostrCrypto.generateKeyPair()
            val wrapContent = NostrCrypto.encryptLegacyBitChatEnvelope(
                plaintext = gson.toJson(seal),
                recipientPublicKeyHex = recipient.publicKeyHex,
                senderPrivateKeyHex = wrapPriv
            )
            return NostrEvent(
                pubkey = wrapPub,
                createdAt = now - 5,
                kind = NostrKind.GIFT_WRAP,
                tags = listOf(listOf("p", recipient.publicKeyHex)),
                content = wrapContent
            ).sign(wrapPriv)
        }

        val fractionalRumor =
            """{"id":"","pubkey":"${sender.publicKeyHex}","created_at":1750000000.5,"kind":14,"tags":[["p","${recipient.publicKeyHex}"]],"content":"hi"}"""
        val stringRumor =
            """{"id":"","pubkey":"${sender.publicKeyHex}","created_at":"1750000000","kind":14,"tags":[["p","${recipient.publicKeyHex}"]],"content":"hi"}"""

        org.junit.Assert.assertNull(
            NostrProtocol.decryptPrivateMessageDetailed(wrapWithRawRumorJson(fractionalRumor), recipient)
        )
        org.junit.Assert.assertNull(
            NostrProtocol.decryptPrivateMessageDetailed(wrapWithRawRumorJson(stringRumor), recipient)
        )
    }

    @Test
    fun `nostr DM notifications fire for admitted NIP-17 and bitchat1 messages when not viewing`() {
        val state = ChatState(scope).apply { setNickname("recipient") }
        val notified = mutableListOf<Triple<String, String, String>>()
        val handler = handlerWithContactNames(
            state = state,
            onNotifyPrivateMessage = { conversationID, senderNickname, message ->
                notified += Triple(conversationID, senderNickname, NotificationTextUtils.buildPrivateMessagePreview(message))
            }
        ) { "Cedar" }
        val recipient = NostrIdentity.generate()
        val now = (System.currentTimeMillis() / 1000).toInt()

        handler.onGiftWrap(textGiftWrap("nostr-dm-1", recipient), "", recipient)
        waitForMessage(state, "nostr-dm-1")

        handler.onGiftWrap(
            privateMessageGiftWrap(
                content = "plain nip17 hello",
                sender = NostrIdentity.generate(),
                recipient = recipient,
                rumorCreatedAt = now - 30,
                giftWrapCreatedAt = now - 5
            ),
            "",
            recipient
        )
        kotlinx.coroutines.runBlocking {
            withTimeout(5_000) {
                while (notified.size < 2) delay(10)
            }
        }

        assertEquals(2, notified.size)
        assertEquals("Cedar", notified[0].second)
        assertEquals("hello", notified[0].third)
        assertEquals("plain nip17 hello", notified[1].third)
    }

    @Test
    fun `backgrounded bitchat1 nostr DM notifies even when that conversation remained selected`() {
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        val convKey = "nostr_${sender.publicKeyHex.take(16)}"
        val state = ChatState(scope).apply {
            setNickname("recipient")
            setSelectedPrivateChatPeer(convKey)
        }
        val notified = mutableListOf<String>()
        val handler = handlerWithContactNames(
            state = state,
            isAppInBackground = { true },
            onNotifyPrivateMessage = { _, _, message ->
                notified += message.id
            }
        ) { "Cedar" }
        val now = (System.currentTimeMillis() / 1000).toInt()
        val giftWrap = privateMessageGiftWrap(
            content = requireNotNull(
                NostrEmbeddedBitChat.encodePMForNostrNoRecipient(
                    content = "hello while backgrounded",
                    messageID = "nostr-bg-1"
                )
            ),
            sender = sender,
            recipient = recipient,
            rumorCreatedAt = now - 30,
            giftWrapCreatedAt = now - 5
        )

        handler.onGiftWrap(giftWrap, "", recipient)
        waitForMessage(state, "nostr-bg-1")
        kotlinx.coroutines.runBlocking {
            withTimeout(5_000) {
                while (notified.isEmpty()) delay(10)
            }
        }

        assertEquals(listOf("nostr-bg-1"), notified)
        assertEquals(
            mapOf(convKey to 1),
            AppStateStore.unreadPrivateMessageIDs.value.mapValues { it.value.size }
        )
    }

    @Test
    fun `a nostr DM whose chat is left during its write is unread and notifies`() {
        val memoryCipher = InMemoryConversationStorageCipher()
        val leavingRepository = ConversationRepository(
            context = RuntimeEnvironment.getApplication(),
            dispatcher = Dispatchers.Unconfined,
            databaseName = conversationDatabaseName,
            storageCipher = object : ConversationStorageCipher by memoryCipher {
                override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                    AppStateStore.hidePrivateChat()
                    return memoryCipher.encrypt(plaintext, associatedData)
                }
            }
        )
        AppStateStore.setConversationRepositoryForTest(leavingRepository)
        try {
            val sender = NostrIdentity.generate()
            val recipient = NostrIdentity.generate()
            val convKey = "nostr_${sender.publicKeyHex.take(16)}"
            val notified = mutableListOf<String>()
            val handler = handlerWithContactNames(
                state = ChatState(scope).apply { setNickname("recipient") },
                onNotifyPrivateMessage = { _, _, message -> notified += message.id }
            ) { "Cedar" }
            val now = (System.currentTimeMillis() / 1000).toInt()
            AppStateStore.showPrivateChat(convKey, owner = this)

            handler.onGiftWrap(
                privateMessageGiftWrap(
                    content = requireNotNull(
                        NostrEmbeddedBitChat.encodePMForNostrNoRecipient("hello", "nostr-left-1")
                    ),
                    sender = sender,
                    recipient = recipient,
                    rumorCreatedAt = now - 30,
                    giftWrapCreatedAt = now - 5
                ),
                "",
                recipient
            )
            kotlinx.coroutines.runBlocking {
                withTimeout(5_000) {
                    while (notified.isEmpty()) delay(10)
                }
            }

            assertEquals(listOf("nostr-left-1"), notified)
            assertEquals(
                mapOf(convKey to setOf("nostr-left-1")),
                AppStateStore.unreadPrivateMessageIDs.value
            )
        } finally {
            AppStateStore.setConversationRepositoryForTest(conversationRepository)
            leavingRepository.closeForTest()
        }
    }

    @Test
    @Config(application = EnglishApplication::class)
    fun `nostr favorite control ignores spoofed control npub and rejects geohash controls`() {
        val application = RuntimeEnvironment.getApplication()
        val favPrefs = application.getSharedPreferences(
            "favorites-nostr-spoof-${UUID.randomUUID()}",
            android.content.Context.MODE_PRIVATE
        )
        com.bitchat.android.favorites.FavoritesPersistenceService.initializeForTesting(
            com.bitchat.android.identity.SecureIdentityStateManager(favPrefs, testOnly = true)
        )
        try {
            val state = ChatState(scope).apply { setNickname("Bob") }
            val dataManager = DataManager(application)
            val seenStore = mock<SeenMessageStore>()
            whenever(seenStore.hasDelivered(any())).thenReturn(false)
            whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)

            val ackedMessageIds = mutableListOf<String>()
            val nostrTransport = mock<NostrTransport>()
            whenever(nostrTransport.sendDeliveryAckAccount(any(), any(), any())).thenAnswer { inv ->
                ackedMessageIds += inv.getArgument<String>(0)
                Unit
            }
            whenever(nostrTransport.sendDeliveryAckGeohash(any(), any(), any())).thenAnswer { inv ->
                ackedMessageIds += inv.getArgument<String>(0)
                Unit
            }
            val handler = NostrDirectMessageHandler(
                application = application,
                state = state,
                privateChatManager = PrivateChatManager(
                    state = state,
                    messageManager = MessageManager(state),
                    dataManager = dataManager,
                    noiseSessionDelegate = mock<NoiseSessionDelegate>(),
                    strings = EnglishStrings
                ),
                updateDeliveryStatus = { _, _ -> },
                scope = scope,
                repo = GeohashRepository(application, state, dataManager, scope),
                dataManager = dataManager,
                seenStoreProvider = { seenStore },
                nostrTransportProvider = { nostrTransport }
            )

            val bob = NostrIdentity.generate()
            val alice = NostrIdentity.generate()
            val mallory = NostrIdentity.generate()
            val aliceNoiseKey = ByteArray(32) { 0x1A }
            com.bitchat.android.favorites.FavoritesPersistenceService.shared.updateFavoriteStatus(
                aliceNoiseKey, "Alice", true
            )
            com.bitchat.android.favorites.FavoritesPersistenceService.shared.updatePeerFavoritedUs(
                aliceNoiseKey, true
            )
            com.bitchat.android.favorites.FavoritesPersistenceService.shared.updateNostrPublicKey(
                aliceNoiseKey, alice.npub
            )
            val now = (System.currentTimeMillis() / 1000).toInt()

            fun sendControl(sender: NostrIdentity, content: String, msgId: String, geohash: String) {
                val embedded = requireNotNull(
                    NostrEmbeddedBitChat.encodePMForNostrNoRecipient(content = content, messageID = msgId)
                )
                handler.onGiftWrap(
                    privateMessageGiftWrap(embedded, sender, bob, now - 60, now - 5),
                    geohash,
                    bob
                )
            }

            // 1. Remote stranger spoofing Alice's npub in [UNFAVORITED] over account DM must not kill Alice's route or get an ACK.
            sendControl(mallory, "[UNFAVORITED]:${alice.npub}", "spoof-unfav-acct", "")
            org.junit.Assert.assertTrue(
                "Spoofed [UNFAVORITED] from Mallory must not clear Alice's theyFavoritedUs",
                com.bitchat.android.favorites.FavoritesPersistenceService.shared
                    .getFavoriteStatus(aliceNoiseKey)?.theyFavoritedUs == true
            )
            assertEquals("Spoofed control must not emit delivery ACK", emptyList<String>(), ackedMessageIds)

            // 2. Geohash DM favorite control must never probe or mutate favorites or emit an ACK.
            sendControl(mallory, "[FAVORITED]:${alice.npub}", "oracle-fav-geo", "zzzzzz")
            sendControl(alice, "[UNFAVORITED]:${alice.npub}", "alice-unfav-geo", "zzzzzz")
            org.junit.Assert.assertTrue(
                "Geohash [UNFAVORITED] must not mutate favorite state",
                com.bitchat.android.favorites.FavoritesPersistenceService.shared
                    .getFavoriteStatus(aliceNoiseKey)?.theyFavoritedUs == true
            )
            assertEquals("Geohash favorite controls must not emit delivery ACKs", emptyList<String>(), ackedMessageIds)

            // 3. Even a known peer sending a mismatched control.npub must not rebind their Noise key or mutate Alice.
            val malloryNoiseKey = ByteArray(32) { 0x2B }
            com.bitchat.android.favorites.FavoritesPersistenceService.shared.updateFavoriteStatus(
                malloryNoiseKey, "Mallory", false
            )
            com.bitchat.android.favorites.FavoritesPersistenceService.shared.updateNostrPublicKey(
                malloryNoiseKey, mallory.npub
            )
            sendControl(mallory, "[FAVORITED]:${alice.npub}", "rebind-attempt", "")
            assertEquals(
                "Known peer sending mismatched control.npub must not rebind its Noise key",
                mallory.npub,
                com.bitchat.android.favorites.FavoritesPersistenceService.shared.findNostrPubkey(malloryNoiseKey)
            )
            assertEquals(emptyList<String>(), ackedMessageIds)

            // 4. Legitimate authenticated [UNFAVORITED] from Alice over account DM succeeds and emits ACK.
            sendControl(alice, "[UNFAVORITED]:${alice.npub}", "alice-unfav-acct", "")
            org.junit.Assert.assertFalse(
                "Authenticated [UNFAVORITED] from Alice over account DM must update theyFavoritedUs",
                com.bitchat.android.favorites.FavoritesPersistenceService.shared
                    .getFavoriteStatus(aliceNoiseKey)?.theyFavoritedUs == true
            )
            assertEquals(listOf("alice-unfav-acct"), ackedMessageIds)
            val aliceContactId = com.bitchat.android.services.ContactIdentityResolver
                .contactConversationIdForNoiseKey(aliceNoiseKey)
            org.junit.Assert.assertTrue(
                "Favorited peer's Nostr notice must stay in its contact conversation",
                state.getPrivateChatsValue()[aliceContactId].orEmpty().any { it.sender == "system" }
            )

            // 5. Non-favorited mapped peer's Nostr notice stays in its nostr_<16hex> DM thread instead of splitting to contact_<fp>.
            val dana = NostrIdentity.generate()
            val danaNoiseKey = ByteArray(32) { 0x3D }
            val danaConvKey = "nostr_${dana.publicKeyHex.take(16)}"
            val danaContactId = com.bitchat.android.services.ContactIdentityResolver
                .contactConversationIdForNoiseKey(danaNoiseKey)
            com.bitchat.android.favorites.FavoritesPersistenceService.shared.updatePeerFavoritedUs(danaNoiseKey, true)
            com.bitchat.android.favorites.FavoritesPersistenceService.shared.updateNostrPublicKey(danaNoiseKey, dana.npub)
            sendControl(dana, "hello from dana", "dana-dm-1", "")
            sendControl(dana, "[UNFAVORITED]:${dana.npub}", "dana-unfav-acct", "")
            val danaMessages = state.getPrivateChatsValue()[danaConvKey].orEmpty()
            assertEquals(
                "Non-favorited peer's DM and favorite notice must remain in the same nostr thread",
                2,
                danaMessages.size
            )
            org.junit.Assert.assertTrue(danaMessages.any { it.sender == "system" })
            org.junit.Assert.assertNull(
                "Non-favorited peer's Nostr notice must not create a split contact conversation",
                state.getPrivateChatsValue()[danaContactId]
            )
        } finally {
            com.bitchat.android.favorites.FavoritesPersistenceService.resetForTesting()
        }
    }

    private fun handlerWithContactNames(
        state: ChatState,
        isAppInBackground: () -> Boolean = { false },
        onNotifyPrivateMessage: (String, String, com.bitchat.android.model.BitchatMessage) -> Unit = { _, _, _ -> },
        contactName: (String) -> String?
    ): NostrDirectMessageHandler {
        val application = RuntimeEnvironment.getApplication()
        val dataManager = DataManager(application)
        val seenStore = mock<SeenMessageStore>()
        whenever(seenStore.hasDelivered(any())).thenReturn(true)
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)
        return NostrDirectMessageHandler(
            application = application,
            state = state,
            privateChatManager = PrivateChatManager(
                state = state,
                messageManager = MessageManager(state),
                dataManager = dataManager,
                noiseSessionDelegate = mock<NoiseSessionDelegate>(),
                strings = EnglishStrings
            ),
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(application, state, dataManager, scope),
            dataManager = dataManager,
            seenStoreProvider = { seenStore },
            contactNameProvider = contactName,
            nostrTransportProvider = { mock<NostrTransport>() },
            isAppInBackground = isAppInBackground,
            onNotifyPrivateMessage = onNotifyPrivateMessage
        )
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
