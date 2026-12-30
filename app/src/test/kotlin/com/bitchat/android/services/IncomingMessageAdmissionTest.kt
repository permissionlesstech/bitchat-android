package com.bitchat.android.services

import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.chat.NoiseSessionDelegate
import com.bitchat.android.chat.PrivateChatManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.conversations.ConversationRepository
import com.bitchat.android.conversations.ConversationStorageCipher
import com.bitchat.android.conversations.InMemoryConversationStorageCipher
import com.bitchat.android.language.EnglishStrings
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.services.routing.MessageRouterAccess
import com.bitchat.android.spam.SpamFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Date
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class IncomingMessageAdmissionTest {
    private lateinit var context: Context
    private lateinit var databaseName: String
    private lateinit var repository: ConversationRepository
    private val repositoriesToClose = mutableListOf<ConversationRepository>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        databaseName = "admission-test-${UUID.randomUUID()}.db"
        repository = ConversationRepository(
            context = context,
            dispatcher = Dispatchers.Unconfined,
            databaseName = databaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        repositoriesToClose += repository
        AppStateStore.setConversationRepositoryForTest(repository)
        AppStateStore.resumePrivateConversationsAfterPanic()
        AppStateStore.clear()
    }

    @After
    fun tearDown() {
        SpamFilter.shared.reset()
        AppStateStore.resumePrivateConversationsAfterPanic()
        AppStateStore.clear()
        AppStateStore.setConversationRepositoryForTest(null)
        repositoriesToClose.forEach(ConversationRepository::closeForTest)
        context.deleteDatabase(databaseName)
        context.deleteDatabase("failing-$databaseName")
    }

    @Test
    fun `private message rejected during panic cannot continue transport dispatch`() {
        assertTrue(runBlocking { AppStateStore.panicClearPrivateConversations() })

        assertFalse(
            IncomingMessageAdmission.admitToAppState(
                privateMessage(id = "during-panic")
            )
        )
        assertTrue(AppStateStore.privateMessages.value.isEmpty())
    }

    @Test
    fun `duplicate private transport delivery is rejected before downstream effects`() {
        val message = privateMessage(id = "same-message-over-two-transports")

        assertTrue(IncomingMessageAdmission.admitToAppState(message))
        assertFalse(IncomingMessageAdmission.admitToAppState(message))
    }

    @Test
    fun `a live recording is stored with its final file, not the partial one`() {
        val live = privateMessage(id = "live-row").copy(content = "/live/partial.mp4")
        assertTrue(AppStateStore.addPrivateMessage("peer-alice", live))
        AppStateStore.upsertPrivateMessage("peer-alice", live.copy(content = "/incoming/final.mp4"))

        AppStateStore.clear()
        repository.reload { snapshot ->
            AppStateStore.restorePrivateConversations(snapshot)
        }
        runBlocking { repository.awaitPendingWrites() }

        assertEquals(
            listOf("/incoming/final.mp4"),
            AppStateStore.privateMessages.value.values.flatten().map { it.content }
        )
    }

    @Test
    fun `older retained replay is rejected after summary-only restart`() {
        val older = privateMessage(id = "older-retained")
        val latest = privateMessage(id = "latest-summary").copy(timestamp = Date(2L))
        assertTrue(IncomingMessageAdmission.admitToAppState(older))
        assertTrue(IncomingMessageAdmission.admitToAppState(latest))

        AppStateStore.clear()
        repository.reload { snapshot ->
            AppStateStore.restorePrivateConversations(snapshot)
        }
        runBlocking { repository.awaitPendingWrites() }
        assertEquals(
            listOf(latest.id),
            AppStateStore.privateMessages.value.getValue("peer-a").map { it.id }
        )

        assertFalse(IncomingMessageAdmission.admitToAppState(older))
        assertEquals(
            listOf(latest.id),
            AppStateStore.privateMessages.value.getValue("peer-a").map { it.id }
        )
    }

    @Test
    fun `delivery receipt persists after older message is unloaded from memory`() {
        val older = privateMessage(id = "older-outgoing").copy(
            sender = "me",
            senderPeerID = "self",
            recipientNickname = "alice",
            deliveryStatus = DeliveryStatus.Sent
        )
        val latest = privateMessage(id = "latest-summary").copy(timestamp = Date(2L))
        assertTrue(AppStateStore.addPrivateMessage("peer-a", older, forceRead = true))
        assertTrue(IncomingMessageAdmission.admitToAppState(latest))
        runBlocking { repository.awaitPendingWrites() }

        AppStateStore.releasePrivateConversationHistory("peer-a")
        assertEquals(
            listOf(latest.id),
            AppStateStore.privateMessages.value.getValue("peer-a").map { it.id }
        )

        val delivered = DeliveryStatus.Delivered(to = "alice", at = Date(3L))
        AppStateStore.updatePrivateMessageStatus(older.id, delivered)
        runBlocking { repository.awaitPendingWrites() }

        val snapshot = runBlocking {
            repository.loadConversationAndWait("peer-a")
        }
        assertEquals(
            delivered,
            snapshot?.chats?.getValue("peer-a")
                ?.single { it.id == older.id }
                ?.deliveryStatus
        )
    }

    @Test
    fun `public and channel messages preserve best effort admission`() {
        val public = BitchatMessage(
            id = "public",
            sender = "alice",
            content = "hello",
            timestamp = Date(1L)
        )
        val channel = public.copy(id = "channel", channel = "#mesh")

        assertTrue(IncomingMessageAdmission.admitToAppState(public))
        assertTrue(IncomingMessageAdmission.admitToAppState(channel))
        assertTrue(AppStateStore.publicMessages.value.contains(public))
    }

    @Test
    fun `a public photo that a peer repeats is refused without leaving its second file`() {
        val photo = publicPhoto("photo.jpg")
        assertTrue(IncomingMessageAdmission.admitToAppState(photo))
        val again = photo.copy(content = publicPhoto("photo (1).jpg").content)

        assertFalse(IncomingMessageAdmission.admitToAppState(again))

        assertEquals(listOf(photo), AppStateStore.publicMessages.value)
        assertTrue(File(photo.content).exists())
        assertFalse(File(again.content).exists())
    }

    @Test
    fun `a public photo from somebody who is blocked is refused without leaving its file`() {
        AppStateStore.setConversationRepositoryForTest(repository) { it.sender == "alice" }
        val photo = publicPhoto("blocked.jpg")

        assertFalse(IncomingMessageAdmission.admitToAppState(photo))

        assertTrue(AppStateStore.publicMessages.value.isEmpty())
        assertFalse(File(photo.content).exists())
    }

    private fun publicPhoto(name: String): BitchatMessage {
        val file = File(context.cacheDir, "images/incoming/$name")
        file.parentFile!!.mkdirs()
        file.writeText("synthetic")
        return BitchatMessage(
            sender = "alice",
            content = file.absolutePath,
            type = BitchatMessageType.Image,
            timestamp = Date(),
            senderPeerID = "0123456789abcdef"
        )
    }

    @Test
    fun `outgoing callback runs only after local echo survives process state clear`() {
        val state = ChatState(TestScope())
        state.setNickname("me")
        val manager = PrivateChatManager(
            state = state,
            messageManager = MessageManager(state),
            dataManager = DataManager(context),
            noiseSessionDelegate = testNoiseDelegate(),
            routerAccess = MessageRouterAccess(context),
            favoritesAccess = FavoritesAccess(context),
            strings = EnglishStrings
        )
        var callbackInvoked = false

        val sent = runBlocking {
            manager.sendPrivateMessageDurably(
                content = "durable outgoing",
                peerID = "peer-a",
                recipientNickname = "alice",
                senderNickname = "me",
                myPeerID = "self"
            ) { _, _, _, _ ->
                callbackInvoked = true
            }
        }

        assertTrue(sent)
        assertTrue(callbackInvoked)
        AppStateStore.clear()
        repository.reload { snapshot ->
            assertEquals(
                "durable outgoing",
                snapshot.chats.getValue("peer-a").single().content
            )
        }
        runBlocking { repository.awaitPendingWrites() }
    }

    @Test
    fun `outgoing messages to different peers keep separate persisted conversations`() {
        val state = ChatState(TestScope())
        state.setNickname("me")
        val manager = PrivateChatManager(
            state = state,
            messageManager = MessageManager(state),
            dataManager = DataManager(context),
            noiseSessionDelegate = testNoiseDelegate(),
            routerAccess = MessageRouterAccess(context),
            favoritesAccess = FavoritesAccess(context),
            strings = EnglishStrings
        )

        runBlocking {
            assertTrue(
                manager.sendPrivateMessageDurably(
                    content = "only for alice",
                    peerID = "peer-a",
                    recipientNickname = "alice",
                    senderNickname = "me",
                    myPeerID = "self"
                ) { _, _, _, _ -> }
            )
            assertTrue(
                manager.sendPrivateMessageDurably(
                    content = "only for bob",
                    peerID = "peer-b",
                    recipientNickname = "bob",
                    senderNickname = "me",
                    myPeerID = "self"
                ) { _, _, _, _ -> }
            )

            val alice = repository.loadConversationAndWait("peer-a")
            val bob = repository.loadConversationAndWait("peer-b")

            assertEquals(
                listOf("only for alice"),
                alice?.chats?.getValue("peer-a")?.map { it.content }
            )
            assertEquals(
                listOf("only for bob"),
                bob?.chats?.getValue("peer-b")?.map { it.content }
            )
        }
    }

    @Test
    fun `outgoing callback is suppressed when durable storage fails`() {
        val failingRepository = ConversationRepository(
            context = context,
            dispatcher = Dispatchers.Unconfined,
            databaseName = "failing-$databaseName",
            storageCipher = object : ConversationStorageCipher {
                override fun encrypt(
                    plaintext: ByteArray,
                    associatedData: ByteArray
                ): ByteArray = error("storage unavailable")

                override fun decrypt(
                    envelope: ByteArray,
                    associatedData: ByteArray
                ): ByteArray = error("storage unavailable")

                override fun destroyKey() = Unit
            }
        )
        repositoriesToClose += failingRepository
        AppStateStore.setConversationRepositoryForTest(failingRepository)
        val state = ChatState(TestScope())
        val manager = PrivateChatManager(
            state = state,
            messageManager = MessageManager(state),
            dataManager = DataManager(context),
            noiseSessionDelegate = testNoiseDelegate(),
            routerAccess = MessageRouterAccess(context),
            favoritesAccess = FavoritesAccess(context),
            strings = EnglishStrings
        )
        var callbackInvoked = false

        val sent = runBlocking {
            manager.sendPrivateMessageDurably(
                "lost",
                "peer-a",
                "alice",
                "me",
                "self"
            ) { _, _, _, _ -> callbackInvoked = true }
        }

        assertFalse(sent)
        assertFalse(callbackInvoked)
        assertTrue(state.getPrivateChatsValue().isEmpty())
    }

    @Test
    fun `public flood from one peer is hidden while private messages still arrive`() {
        val peer = "flood-${UUID.randomUUID()}"
        val admitted = (1..7).map { index ->
            IncomingMessageAdmission.admitToAppState(
                BitchatMessage(
                    id = "$peer-$index",
                    sender = "flooder",
                    content = "hi $index",
                    timestamp = Date(),
                    senderPeerID = peer
                )
            )
        }

        assertEquals(listOf(true, true, true, true, true, true, false), admitted)
        assertFalse(AppStateStore.publicMessages.value.any { it.id == "$peer-7" })
        assertTrue(
            IncomingMessageAdmission.admitToAppState(
                privateMessage(id = "$peer-dm").copy(senderPeerID = peer)
            )
        )
    }

    @Test
    fun `peer calling itself system is still spam filtered`() {
        val peer = "system-nick-${UUID.randomUUID()}"
        val admitted = (1..7).map { index ->
            IncomingMessageAdmission.admitToAppState(
                BitchatMessage(
                    id = "$peer-$index",
                    sender = "system",
                    content = "hi $index",
                    timestamp = Date(),
                    senderPeerID = peer
                )
            )
        }

        assertFalse(admitted.last())
    }

    @Test
    fun `app notices are never spam filtered`() {
        val run = UUID.randomUUID().toString()
        val admitted = (1..10).map { index ->
            IncomingMessageAdmission.admitToAppState(
                BitchatMessage.appNotice("peer$index favorited you — $run")
            )
        }

        assertTrue(admitted.all { it })
    }

    @Test
    fun `mesh history from hours ago is shown when it syncs in one burst`() {
        SpamFilter.shared.reset()
        val now = System.currentTimeMillis()
        val words = listOf("gate", "coffee", "jacket", "battery", "rain", "tonight", "shuttle", "keys", "water", "drums")
        val admitted = words.mapIndexed { i, word ->
            IncomingMessageAdmission.admitToAppState(
                BitchatMessage(
                    id = "synced-$i",
                    sender = "alice",
                    content = "$word ".repeat(2) + word.reversed() + i,
                    senderPeerID = "1122334455667788",
                    timestamp = Date(now - (300 - i * 20) * 60_000L)
                )
            )
        }
        assertEquals(List(words.size) { true }, admitted)
    }

    private fun privateMessage(id: String) = BitchatMessage(
        id = id,
        sender = "alice",
        content = "secret",
        timestamp = Date(1L),
        isPrivate = true,
        senderPeerID = "peer-a"
    )

    private fun testNoiseDelegate() = object : NoiseSessionDelegate {
        override fun hasEstablishedSession(peerID: String) = false
        override fun initiateHandshake(peerID: String) = Unit
        override fun getMyPeerID() = "self"
    }
}
