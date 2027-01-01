package com.bitchat.android.nostr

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

    private fun handlerWithContactNames(
        state: ChatState,
        isAppInBackground: () -> Boolean = { false },
        onNotifyPrivateMessage: (String, String, com.bitchat.android.model.BitchatMessage) -> Unit = { _, _, _ -> },
        clockSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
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
            clockSeconds = clockSeconds,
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

    @Test
    fun `remote Nostr invite acceptance from unknown sender binds Noise identity and rejects spoofed npub`() {
        val application = RuntimeEnvironment.getApplication()
        val prefs = application.getSharedPreferences("nostr-dm-invite-test", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val identityManager = com.bitchat.android.identity.SecureIdentityStateManager(prefs, testOnly = true)
        com.bitchat.android.favorites.FavoritesPersistenceService.initializeForTesting(identityManager)
        // The mesh has not started, so our own key comes from the store.
        val myNoiseKey = ByteArray(32) { (it + 0x71).toByte() }
        identityManager.saveStaticKey(ByteArray(32) { 5 }, myNoiseKey)
        try {
            val state = ChatState(scope).apply { setNickname("inviter") }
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
            whenever(seenStore.hasDelivered(any())).thenReturn(false)
            whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)
            val nostrTransport = mock<NostrTransport>()
            val handler = NostrDirectMessageHandler(
                application = application,
                state = state,
                privateChatManager = privateChatManager,
                updateDeliveryStatus = { _, _ -> },
                scope = scope,
                repo = GeohashRepository(application, state, dataManager, scope),
                dataManager = dataManager,
                seenStoreProvider = { seenStore },
                nostrTransportProvider = { nostrTransport },
                strings = EnglishStrings
            )

            val inviteeNostr = NostrIdentity.generate()
            val inviterNostr = NostrIdentity.generate()
            val inviteeNoise = ByteArray(32) { (it + 0x31).toByte() }
            val edPriv = org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters(
                ByteArray(32) { (it + 0x41).toByte() },
                0
            )
            val edPub = edPriv.generatePublicKey().encoded
            val invite = requireNotNull(
                com.bitchat.android.invite.FriendInvite.makeSigned(
                    nickname = "invitee",
                    noisePublicKey = inviteeNoise,
                    signingPublicKey = edPub,
                    nostrIdentity = inviteeNostr,
                    signWithEd25519 = { msg ->
                        org.bouncycastle.crypto.signers.Ed25519Signer().run {
                            init(true, edPriv)
                            update(msg, 0, msg.size)
                            generateSignature()
                        }
                    }
                )
            )
            val now = (System.currentTimeMillis() / 1000).toInt()

            // 1. Spoofed sender sending someone else's signed invite bundle is rejected (no ACK, no favorite).
            val spoofSender = NostrIdentity.generate()
            val spoofWrap = privateMessageGiftWrap(
                content = requireNotNull(
                    NostrEmbeddedBitChat.encodePMForNostr(
                        content = invite.favoriteAcceptancePayload(includeEd25519Binding = true),
                        messageID = "spoof-fav",
                        recipientPeerID = "0011223344556677",
                        senderPeerID = invite.shortPeerID
                    )
                ),
                sender = spoofSender,
                recipient = inviterNostr,
                rumorCreatedAt = now,
                giftWrapCreatedAt = now
            )
            handler.onGiftWrap(spoofWrap, geohash = "", identity = inviterNostr)
            org.junit.Assert.assertNull(
                com.bitchat.android.favorites.FavoritesPersistenceService.shared.getFavoriteStatus(inviteeNoise)
            )

            // 2. Geohash DM carrying a favorite bundle is rejected.
            val geohashWrap = privateMessageGiftWrap(
                content = requireNotNull(
                    NostrEmbeddedBitChat.encodePMForNostr(
                        content = invite.favoriteAcceptancePayload(includeEd25519Binding = true),
                        messageID = "geohash-fav",
                        recipientPeerID = "0011223344556677",
                        senderPeerID = invite.shortPeerID
                    )
                ),
                sender = inviteeNostr,
                recipient = inviterNostr,
                rumorCreatedAt = now,
                giftWrapCreatedAt = now
            )
            handler.onGiftWrap(geohashWrap, geohash = "u4pru", identity = inviterNostr)
            org.junit.Assert.assertNull(
                com.bitchat.android.favorites.FavoritesPersistenceService.shared.getFavoriteStatus(inviteeNoise)
            )

            // 3. Authenticated account DM from inviteeNostr registers Noise key, sets theyFavoritedUs, and posts notice under contact_<fp>.
            val validWrap = privateMessageGiftWrap(
                content = requireNotNull(
                    NostrEmbeddedBitChat.encodePMForNostr(
                        content = invite.favoriteAcceptancePayload(includeEd25519Binding = true),
                        messageID = "valid-fav",
                        recipientPeerID = "0011223344556677",
                        senderPeerID = invite.shortPeerID
                    )
                ),
                sender = inviteeNostr,
                recipient = inviterNostr,
                rumorCreatedAt = now,
                giftWrapCreatedAt = now
            )
            // Blocked by their Noise identity, they reach us no better with a Nostr key we never saw.
            dataManager.addBlockedUser(invite.noiseFingerprint)
            val blockedWrap = privateMessageGiftWrap(
                content = requireNotNull(
                    NostrEmbeddedBitChat.encodePMForNostr(
                        content = invite.favoriteAcceptancePayload(includeEd25519Binding = true),
                        messageID = "blocked-fav",
                        recipientPeerID = "0011223344556677",
                        senderPeerID = invite.shortPeerID
                    )
                ),
                sender = inviteeNostr,
                recipient = inviterNostr,
                rumorCreatedAt = now,
                giftWrapCreatedAt = now
            )
            handler.onGiftWrap(blockedWrap, geohash = "", identity = inviterNostr)
            org.junit.Assert.assertNull(
                com.bitchat.android.favorites.FavoritesPersistenceService.shared.getFavoriteStatus(inviteeNoise)
            )
            dataManager.removeBlockedUser(invite.noiseFingerprint)
            handler.onGiftWrap(validWrap, geohash = "", identity = inviterNostr)

            val rel = com.bitchat.android.favorites.FavoritesPersistenceService.shared.getFavoriteStatus(inviteeNoise)
            org.junit.Assert.assertNotNull(rel)
            org.junit.Assert.assertTrue(rel!!.theyFavoritedUs)
            // Enough to offer them for a group, by the name they gave.
            org.junit.Assert.assertFalse(rel.isFavorite)
            assertEquals("invitee", rel.peerNickname)
            org.junit.Assert.assertArrayEquals(edPub, rel.peerSigningPublicKey)
            assertEquals(invite.nostrNpub, rel.peerNostrPublicKey)
            assertEquals(
                invite.nostrNpub,
                com.bitchat.android.favorites.FavoritesPersistenceService.shared.findNostrPubkeyForPeerID(invite.shortPeerID)
            )
            kotlinx.coroutines.runBlocking {
                withTimeout(5_000) {
                    while (state.getPrivateChatsValue()[invite.contactConversationID].orEmpty().isEmpty()) {
                        delay(10)
                    }
                }
            }
            org.junit.Assert.assertTrue(
                state.getPrivateChatsValue()[invite.contactConversationID].orEmpty().isNotEmpty()
            )

            fun receive(content: String, messageID: String, sender: NostrIdentity) = handler.onGiftWrap(
                privateMessageGiftWrap(
                    content = requireNotNull(
                        NostrEmbeddedBitChat.encodePMForNostr(content, messageID, "0011223344556677", invite.shortPeerID)
                    ),
                    sender = sender,
                    recipient = inviterNostr,
                    rumorCreatedAt = now,
                    giftWrapCreatedAt = now
                ),
                geohash = "",
                identity = inviterNostr
            )

            // 4. Blocked since then, they change nothing with a plain message either.
            dataManager.addBlockedUser(invite.noiseFingerprint)
            receive("[UNFAVORITED]:${invite.nostrNpub}", "blocked-unfav", inviteeNostr)
            org.junit.Assert.assertTrue(
                com.bitchat.android.favorites.FavoritesPersistenceService.shared
                    .getFavoriteStatus(inviteeNoise)!!.theyFavoritedUs
            )

            // 5. Nobody becomes a contact under our own Noise key.
            val impostor = NostrIdentity.generate()
            val ownKeyClaim = requireNotNull(
                com.bitchat.android.invite.FriendInvite.makeSigned("me", myNoiseKey, edPub, impostor)
            )
            receive(ownKeyClaim.favoriteAcceptancePayload(includeEd25519Binding = false), "own-key", impostor)
            org.junit.Assert.assertNull(
                com.bitchat.android.favorites.FavoritesPersistenceService.shared.getFavoriteStatus(myNoiseKey)
            )
        } finally {
            com.bitchat.android.favorites.FavoritesPersistenceService.resetForTesting()
        }
    }

    @Test
    fun `forged or implausible-timestamp gift wrap does not poison dedup for genuine gift wrap with same id`() {
        val recipient = NostrIdentity.generate()
        val state = ChatState(scope).apply { setNickname("recipient") }
        var clockReads = 0
        val handler = handlerWithContactNames(
            state = state,
            clockSeconds = {
                clockReads++
                System.currentTimeMillis() / 1000L
            }
        ) { null }

        val genuine = textGiftWrap("msg-unpoisoned-1", recipient)
        val forgedInvalidSig = genuine.copy(sig = "00".repeat(64))
        val forgedBadTimestamp = genuine.copy(createdAt = 1)

        handler.onGiftWrap(forgedInvalidSig, geohash = "", identity = recipient)
        handler.onGiftWrap(forgedBadTimestamp, geohash = "", identity = recipient)
        assertEquals(0, state.getPrivateChatsValue().values.flatten().size)

        handler.onGiftWrap(genuine, geohash = "", identity = recipient)
        waitForMessage(state, "msg-unpoisoned-1")
        assertEquals(listOf("msg-unpoisoned-1"), state.getPrivateChatsValue().values.flatten().map { it.id })

        // Verified duplicate hits the fast-path read-only check before entering processGiftWrap.
        val clockReadsAfterGenuine = clockReads
        handler.onGiftWrap(genuine, geohash = "", identity = recipient)
        assertEquals(clockReadsAfterGenuine, clockReads)
        assertEquals(1, state.getPrivateChatsValue().values.flatten().size)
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
