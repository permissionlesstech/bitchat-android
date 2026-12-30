package com.bitchat.android.ui.chat

import android.app.Application
import android.os.Build
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.chat.PrivateChatManager
import com.bitchat.android.chat.session.ChatSessionScope
import com.bitchat.android.chat.session.ContactFavorites
import com.bitchat.android.chat.session.ConversationDirectory
import com.bitchat.android.chat.session.GeohashSession
import com.bitchat.android.chat.session.MeshAccess
import com.bitchat.android.chat.session.PrivateChatSession
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.conversations.ConversationRepository
import com.bitchat.android.conversations.InMemoryConversationStorageCipher
import com.bitchat.android.conversations.SeenMessageStore
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.language.EnglishStrings
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.services.ConversationListPreferences
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.FavoritesAccess
import com.bitchat.android.services.routing.MessageRouterAccess
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class PrivateGroupUnreadLifecycleTest {
    private lateinit var app: Application
    private lateinit var dbName: String
    private lateinit var cipher: InMemoryConversationStorageCipher
    private lateinit var repository: ConversationRepository
    private lateinit var sessionScope: ChatSessionScope
    private lateinit var state: ChatState
    private lateinit var privateChatSession: PrivateChatSession
    private lateinit var directory: ConversationDirectory
    private lateinit var group: BitchatGroup

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        dbName = "group-unread-lifecycle-${UUID.randomUUID()}.db"
        cipher = InMemoryConversationStorageCipher()
        AppStateStore.resumePrivateConversationsAfterPanic()
        AppStateStore.clear()
        repository = ConversationRepository(
            context = app,
            databaseName = dbName,
            storageCipher = cipher
        )
        AppStateStore.setConversationRepositoryForTest(repository)

        sessionScope = ChatSessionScope.forTest(
            CoroutineScope(SupervisorJob() + Dispatchers.Default)
        )
        state = ChatState(sessionScope.scope)
        val dataManager = DataManager(app)
        val messageManager = MessageManager(state)
        val privateChatManager = PrivateChatManager(
            state = state,
            messageManager = messageManager,
            dataManager = dataManager,
            noiseSessionDelegate = mock(),
            routerAccess = MessageRouterAccess(app),
            favoritesAccess = FavoritesAccess(app),
            strings = EnglishStrings
        )
        val notificationManager = mock<NotificationManager>()
        val geohashSession = mock<GeohashSession>()
        val groupRuntime = mock<GroupRuntime>()
        group = BitchatGroup(
            groupID = ByteArray(16) { 0x42 },
            name = "Trail Crew",
            epoch = 1,
            members = listOf(GroupMember("ab".repeat(32), ByteArray(32), "alice")),
            creatorFingerprint = "ab".repeat(32)
        )
        whenever(groupRuntime.groups).thenReturn(MutableStateFlow(listOf(group)))
        whenever(groupRuntime.unseenGroupIDs).thenReturn(MutableStateFlow(emptySet()))
        whenever(groupRuntime.groupAddedAtMs).thenReturn(MutableStateFlow(mapOf(group.peerID to 1L)))
        whenever(groupRuntime.crewPins).thenReturn(MutableStateFlow(emptyMap()))

        val meshService = mock<MeshService>()
        whenever(meshService.myPeerID).thenReturn("my-peer-id")
        whenever(meshService.getIdentityFingerprint()).thenReturn("cd".repeat(32))
        val meshAccess = mock<MeshAccess>()
        whenever(meshAccess.unified).thenReturn(meshService)
        whenever(meshAccess.myPeerID).thenReturn("my-peer-id")

        privateChatSession = PrivateChatSession(
            application = app,
            state = state,
            privateChatManager = privateChatManager,
            notificationManager = notificationManager,
            geohashSession = geohashSession,
            groupRuntime = groupRuntime,
            meshAccess = meshAccess,
            sessionScope = sessionScope
        )
        val conversationListPreferences = mock<ConversationListPreferences>()
        whenever(conversationListPreferences.pinned).thenReturn(MutableStateFlow(emptySet()))
        whenever(conversationListPreferences.muted).thenReturn(MutableStateFlow(emptySet()))
        whenever(conversationListPreferences.drafts).thenReturn(MutableStateFlow(emptyMap()))
        directory = ConversationDirectory(
            application = app,
            state = state,
            privateChatManager = privateChatManager,
            notificationManager = notificationManager,
            conversationListPreferences = conversationListPreferences,
            seenMessageStore = mock<SeenMessageStore>(),
            contactFavorites = mock<ContactFavorites>(),
            privateChatSession = privateChatSession,
            groupRuntime = groupRuntime,
            meshAccess = meshAccess,
            routerAccess = MessageRouterAccess(app),
            favoritesAccess = FavoritesAccess(app),
            sessionScope = sessionScope
        )
    }

    @After
    fun tearDown() {
        sessionScope.clear()
        AppStateStore.setConversationRepositoryForTest(null)
        AppStateStore.resumePrivateConversationsAfterPanic()
        AppStateStore.clear()
        app.deleteDatabase(dbName)
    }

    @Test
    fun `private group unread drops to zero when viewed and tracks background or info arrivals`() =
        runBlocking {
            val groupID = group.peerID
            val activityOwner = Any()

            // 3 incoming messages arrive while not viewing the group.
            listOf("g1", "g2", "g3").forEachIndexed { idx, id ->
                assertTrue(AppStateStore.addPrivateMessage(groupID, groupMessage(id, idx + 1L)))
            }
            AppStateStore.awaitConversationPersistence()
            awaitGroupUnreadCount(groupID, expected = 3)

            // openGroup cancelled before the thread ever became visible leaves unread untouched.
            privateChatSession.openGroup(groupID)
            privateChatSession.cancelPendingOpen()
            awaitGroupUnreadCount(groupID, expected = 3)

            // Opening and showing the thread clears unread count to 0 immediately.
            assertTrue(privateChatSession.start(groupID))
            privateChatSession.setVisibleConversation(groupID, activityOwner)
            AppStateStore.awaitConversationPersistence()
            awaitGroupUnreadCount(groupID, expected = 0)

            // Thread goes off-screen (backgrounded or Info page on top) while remaining selected.
            privateChatSession.clearVisibleConversation(activityOwner)
            assertTrue(AppStateStore.addPrivateMessage(groupID, groupMessage("g4", 4L)))
            assertTrue(AppStateStore.addPrivateMessage(groupID, groupMessage("g5", 5L)))
            AppStateStore.awaitConversationPersistence()
            awaitGroupUnreadCount(groupID, expected = 2)

            // Returning to the foreground thread clears both unread messages.
            privateChatSession.setVisibleConversation(groupID, activityOwner)
            AppStateStore.awaitConversationPersistence()
            awaitGroupUnreadCount(groupID, expected = 0)

            // Leaving the chat and releasing history keeps unread at 0.
            privateChatSession.end(expectedConversationID = groupID)
            awaitGroupUnreadCount(groupID, expected = 0)

            // Reloading SQLite confirms is_read = 1 persisted for all 5 messages.
            AppStateStore.clear()
            val reloadedRepo = ConversationRepository(
                context = app,
                databaseName = dbName,
                storageCipher = cipher
            )
            AppStateStore.setConversationRepositoryForTest(reloadedRepo)
            val restored = CompletableDeferred<Unit>()
            reloadedRepo.initialize { snapshot ->
                AppStateStore.restorePrivateConversations(snapshot)
                restored.complete(Unit)
            }
            restored.await()
            assertTrue(AppStateStore.unreadPrivateMessageIDs.value.isEmpty())
        }

    @Test
    fun `swipe mark unread on group clears when the thread is viewed again`() =
        runBlocking {
            val groupID = group.peerID
            val activityOwner = Any()

            assertTrue(AppStateStore.addPrivateMessage(groupID, groupMessage("g1", 1L), forceRead = true))
            AppStateStore.awaitConversationPersistence()
            awaitGroupUnreadCount(groupID, expected = 0)

            assertTrue(directory.setConversationRead(groupID, isRead = false))
            awaitGroupUnreadCount(groupID, expected = 1)

            assertTrue(privateChatSession.start(groupID))
            privateChatSession.setVisibleConversation(groupID, activityOwner)
            AppStateStore.awaitConversationPersistence()
            awaitGroupUnreadCount(groupID, expected = 0)
        }

    private suspend fun awaitGroupUnreadCount(groupID: String, expected: Int) {
        withTimeout(5_000L) {
            while (true) {
                val summary = directory.conversations.value.firstOrNull { it.conversationID == groupID }
                if (summary != null && summary.unreadCount == expected) return@withTimeout
                delay(15)
            }
        }
        assertEquals(
            expected,
            directory.conversations.value.first { it.conversationID == groupID }.unreadCount
        )
    }

    private fun groupMessage(id: String, time: Long) = BitchatMessage(
        id = id,
        sender = "alice",
        content = "group-$id",
        timestamp = Date(time),
        isPrivate = true,
        recipientNickname = group.name,
        senderPeerID = "abababababababab",
        author = MessageAuthor.Other
    )
}
