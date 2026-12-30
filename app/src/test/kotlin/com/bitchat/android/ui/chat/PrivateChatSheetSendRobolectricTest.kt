package com.bitchat.android.ui.chat

import com.bitchat.android.chat.session.ConversationDeletionNotice
import com.bitchat.android.chat.session.ConversationDirectory
import com.bitchat.android.chat.session.MessageSender
import com.bitchat.android.chat.session.PublicTimeline
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.conversations.ConversationRepository
import com.bitchat.android.conversations.InMemoryConversationStorageCipher
import com.bitchat.android.conversations.SeenMessageStore
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.identity.PeerFingerprintManager
import com.bitchat.android.language.EnglishApplication
import com.bitchat.android.language.EnglishStrings
import com.bitchat.android.services.routing.MessageOutboxStore
import com.bitchat.android.services.routing.MessageRouter
import kotlinx.coroutines.test.advanceTimeBy
import org.junit.Assert.assertFalse
import com.bitchat.android.groups.GroupIds
import org.junit.Assert.assertTrue
import java.util.Date
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import kotlinx.coroutines.launch
import android.app.Application
import kotlinx.coroutines.test.TestScope
import com.bitchat.android.services.ConversationListPreferences
import com.bitchat.android.model.ReplyTarget
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.R
import android.os.Build
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.MeshService
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID
import com.bitchat.android.services.DataManager
import com.bitchat.android.service.notifications.NotificationManager

/**
 * Text typed into a private-chat sheet is addressed to that sheet's peer. It must reach that
 * peer or be refused, whatever the selected private chat happens to be at that moment.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE, application = EnglishApplication::class)
@OptIn(ExperimentalCoroutinesApi::class)
class PrivateChatSheetSendRobolectricTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var sessionScope: CoroutineScope
    private val application: Application = RuntimeEnvironment.getApplication()
    private val blockedPeerID = "1111111111111111"
    private val otherPeerID = "2222222222222222"
    private val previousPeerID = "3333333333333333"
    private val blockedFingerprint = "synthetic-blocked-fingerprint"
    private lateinit var mesh: MeshService
    private lateinit var viewModel: ChatViewModel
    private lateinit var conversationRepository: ConversationRepository
    private val conversationDatabaseName = "private-sheet-send-${UUID.randomUUID()}.db"
    // ChatViewModel's preferences need an identity store, which needs the AndroidKeyStore.
    private lateinit var identityConstruction: MockedConstruction<SecureIdentityStateManager>
    // Its notification channels need string resources, which JVM tests here do not package.
    private lateinit var notificationConstruction: MockedConstruction<NotificationManager>

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        AppStateStore.clear()
        MessageRouter.disableSchedulerForTesting = true
        MessageRouter.resetForTesting()
        MessageRouter.outboxStoreFactory = {
            MessageOutboxStore(
                File(application.cacheDir, "sheet-send-outbox-${UUID.randomUUID()}.sealed"),
                InMemoryConversationStorageCipher()
            )
        }
        mesh = mock()
        whenever(mesh.myPeerID).thenReturn("aaaaaaaaaaaaaaaa")
        whenever(mesh.getPeerNicknames()).thenReturn(emptyMap())
        // ChatViewModel reads the persisted blocklist once, during construction.
        DataManager(application).addBlockedUser(blockedFingerprint)
        identityConstruction = Mockito.mockConstruction(SecureIdentityStateManager::class.java)
        notificationConstruction = Mockito.mockConstruction(NotificationManager::class.java)
        // Built lazily on an IO thread otherwise, where the thread-scoped stub above does not apply.
        SeenMessageStore.getInstance(application)
        ConversationListPreferences.getInstance(application).clearInMemory()
        sessionScope = CoroutineScope(SupervisorJob() + dispatcher)
        viewModel = createChatViewModelForTest(
            application = application,
            bluetoothMeshService = mock<BluetoothMeshService>(),
            unifiedMeshService = mesh,
            scope = sessionScope
        )
        // Set after construction, which installs the keystore-backed repository.
        conversationRepository = ConversationRepository(
            context = application,
            dispatcher = Dispatchers.Unconfined,
            databaseName = conversationDatabaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        AppStateStore.setConversationRepositoryForTest(conversationRepository)
        PeerFingerprintManager.getInstance().updatePeerIDMapping(
            oldPeerID = null,
            newPeerID = blockedPeerID,
            fingerprint = blockedFingerprint
        )
    }

    @After
    fun tearDown() {
        sessionScope.cancel()
        AppStateStore.setConversationRepositoryForTest(null)
        conversationRepository.closeForTest()
        application.deleteDatabase(conversationDatabaseName)
        notificationConstruction.close()
        identityConstruction.close()
        PeerFingerprintManager.getInstance().clearAllFingerprints()
        DataManager(application).removeBlockedUser(blockedFingerprint)
        MessageRouter.resetForTesting()
        MessageRouter.disableSchedulerForTesting = false
        AppStateStore.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `text sent from a blocked peer's sheet never reaches the public mesh`() = runTest(dispatcher) {
        viewModel.showPrivateChatSheet(blockedPeerID)
        var accepted: Boolean? = null

        viewModel.sendPrivateChatSheetMessage(blockedPeerID, "for the sheet only") { accepted = it }
        runCurrent()

        verify(mesh, never()).sendMessage(any(), any(), anyOrNull(), any())
        assertEquals(false, accepted)
    }

    @Test
    fun `slash action from a sheet is refused while another conversation is selected`() = runTest(dispatcher) {
        viewModel.showPrivateChatSheet(blockedPeerID)
        var accepted: Boolean? = null

        viewModel.sendPrivateChatSheetMessage(blockedPeerID, "/hug someone") { accepted = it }
        runCurrent()

        verify(mesh, never()).sendMessage(any(), any(), anyOrNull(), any())
        assertEquals(false, accepted)
    }

    @Test
    fun `sheet text goes to its own peer before the sheet's chat has started`() = runTest(dispatcher) {
        viewModel.showPrivateChatSheet(otherPeerID)

        viewModel.sendPrivateChatSheetMessage(otherPeerID, "draft sent early")
        runCurrent()

        verify(mesh, never()).sendMessage(any(), any(), anyOrNull(), any())
        assertEquals(listOf("draft sent early"), sentTextIn(otherPeerID))
    }

    @Test
    fun `sheet text goes to its own peer while another chat is still selected`() = runTest(dispatcher) {
        viewModel.startPrivateChat(previousPeerID)
        viewModel.showPrivateChatSheet(otherPeerID)

        viewModel.sendPrivateChatSheetMessage(otherPeerID, "meant for the new sheet")
        runCurrent()

        verify(mesh, never()).sendMessage(any(), any(), anyOrNull(), any())
        assertEquals(listOf("meant for the new sheet"), sentTextIn(otherPeerID))
        assertEquals(emptyList<String>(), sentTextIn(previousPeerID))
    }

    @Test
    fun `a command that waited for its photo is refused once a private chat is open`() = runTest(dispatcher) {
        val pressedIn = viewModel.currentPublicTimeline()
        viewModel.startPrivateChat(previousPeerID)
        val open = viewModel.selectedPrivateChatPeer.value
        var accepted: Boolean? = null

        viewModel.sendComposerMessage("timeline:mesh", "/hug fixture-otter", pressedIn) { accepted = it }
        runCurrent()

        assertEquals(false, accepted)
        assertEquals(open, viewModel.selectedPrivateChatPeer.value)
        assertNotEquals(null, open)
        verify(mesh, never()).sendMessage(any(), any(), anyOrNull(), any())
    }

    @Test
    fun `a command from the public chat leaves the private chat just left alone`() =
        runTest(dispatcher) {
            viewModel.startPrivateChat(previousPeerID)
            viewModel.sendPrivateChatSheetMessage(previousPeerID, "worth keeping")
            runCurrent()
            assertEquals(previousPeerID, viewModel.selectedPrivateChatPeer.value)

            viewModel.sendComposerMessage("timeline:mesh", "/hug fixture-otter")
            runCurrent()

            verify(mesh).sendMessage(argThat { contains("fixture-otter") }, any(), anyOrNull(), any())
            assertEquals(listOf("worth keeping"), sentTextIn(previousPeerID))

            viewModel.startPrivateChat(previousPeerID)
            runCurrent()
            assertEquals(previousPeerID, viewModel.selectedPrivateChatPeer.value)
            viewModel.sendComposerMessage("timeline:mesh", "/clear")
            runCurrent()

            assertEquals(listOf("worth keeping"), sentTextIn(previousPeerID))
        }

    @Test
    fun `text from the public chat stays public while the private chat just left is still selected`() =
        runTest(dispatcher) {
            viewModel.startPrivateChat(previousPeerID)
            runCurrent()
            assertEquals(previousPeerID, viewModel.selectedPrivateChatPeer.value)
            var accepted: Boolean? = null

            viewModel.sendComposerMessage("timeline:mesh", "hello everyone") { accepted = it }
            runCurrent()

            verify(mesh).sendMessage(eq("hello everyone"), any(), anyOrNull(), any())
            assertEquals(true, accepted)
            assertEquals(emptyList<String>(), sentTextIn(previousPeerID))
        }

    @Test
    fun `text that waited for its photo goes where Send was pressed`() = runTest(dispatcher) {
        val pressedIn = PublicTimeline(channel = "#synthetic", location = null)
        assertNotEquals(pressedIn, viewModel.currentPublicTimeline())
        var accepted: Boolean? = null

        viewModel.sendComposerMessage("channel:#synthetic", "for the channel", pressedIn) { accepted = it }
        runCurrent()

        verify(mesh).sendMessage(eq("for the channel"), any(), eq("#synthetic"), any())
        assertEquals(true, accepted)

        viewModel.sendComposerMessage("channel:#synthetic", "/clear", pressedIn) { accepted = it }
        assertEquals(false, accepted)
    }

    private val place = GeohashChannel(GeohashChannelLevel.CITY, "s0000")
    private val placeComposer = "timeline:geo:s0000"

    /** Shows [place], then loses it before the screen hears of that. */
    private fun TestScope.losePlace(sendFromPlace: () -> Unit) {
        val locations = LocationChannelManager.getInstance(application)
        try {
            locations.selectManual(place)
            runCurrent()
            assertEquals(ChannelID.Location(place), viewModel.selectedLocationChannel.value)
            locations.select(ChannelID.Mesh)
            sendFromPlace()
            runCurrent()
        } finally {
            locations.select(ChannelID.Mesh)
        }
    }

    private fun meshNotices() =
        AppStateStore.publicMessages.value.filter { it.isAppNotice }.map { it.content }

    @Test
    fun `text for a location channel that was just lost is refused, and the chat says so`() =
        runTest(dispatcher) {
            for (text in listOf("for that place only", "/hug fixture-otter")) {
                var accepted: Boolean? = null

                losePlace { viewModel.sendComposerMessage(placeComposer, text) { accepted = it } }

                assertEquals(false, accepted)
                assertEquals(
                    listOf(EnglishStrings.get(R.string.geohash_not_sent_location)), meshNotices()
                )
                assertEquals(emptyMap<String, Any>(), AppStateStore.channelMessages.value.filterValues { it.isNotEmpty() })
                verify(mesh, never()).sendMessage(any(), any(), anyOrNull(), any())
                AppStateStore.clearPublicMessages()
            }
        }

    @Test
    fun `refused text and its reply return to the public chat they were typed in`() = runTest(dispatcher) {
        val reply = ReplyTarget("m", "fixture-otter", "hi")
        viewModel.startReply(placeComposer, reply)

        losePlace {
            viewModel.sendComposerMessage(placeComposer, "for that place only")
            assertNull(viewModel.replyTargets.value[placeComposer])
        }

        assertEquals("for that place only", viewModel.timelineDrafts[placeComposer].text)
        assertEquals("", viewModel.timelineDrafts["timeline:mesh"].text)
        assertEquals(reply, viewModel.replyTargets.value[placeComposer])
    }

    @Test
    fun `refused private text returns to its draft, also once its chat is closed`() = runTest(dispatcher) {
        viewModel.showPrivateChatSheet(blockedPeerID)

        viewModel.sendPrivateChatSheetComposerMessage(blockedPeerID, "too late")
        runCurrent()

        assertNull(viewModel.privateChatSheetPeer.value)
        assertEquals("too late", viewModel.conversationDraft(blockedPeerID))
    }

    @Test
    fun `refused send closes a sheet whose peer was blocked after it opened`() = runTest(dispatcher) {
        viewModel.showPrivateChatSheet(blockedPeerID)

        viewModel.sendPrivateChatSheetMessage(blockedPeerID, "too late")
        runCurrent()

        assertNull(viewModel.privateChatSheetPeer.value)
    }

    @Test
    fun `a sheet that cannot start its chat closes and leaves nothing selected`() = runTest(dispatcher) {
        viewModel.startPrivateChat(previousPeerID)
        viewModel.showPrivateChatSheet(blockedPeerID)

        viewModel.startPrivateChat(blockedPeerID)
        runCurrent()

        assertNull(viewModel.privateChatSheetPeer.value)
        assertNull(viewModel.selectedPrivateChatPeer.value)
    }

    @Test
    fun `a stale refused start does not close a sheet opened for someone else`() = runTest(dispatcher) {
        viewModel.showPrivateChatSheet(otherPeerID)

        viewModel.startPrivateChat(blockedPeerID)
        runCurrent()

        assertEquals(otherPeerID, viewModel.privateChatSheetPeer.value)
    }

    @Test
    fun `deletePrivateConversation cancels pending outbox messages for deleted peer only`() = runTest(dispatcher) {
        viewModel.showPrivateChatSheet(otherPeerID)
        viewModel.sendPrivateChatSheetMessage(otherPeerID, "pending delete me")
        viewModel.showPrivateChatSheet(previousPeerID)
        viewModel.sendPrivateChatSheetMessage(previousPeerID, "pending keep me")
        runCurrent()

        val router = MessageRouter.tryGetInstance()
        assertNotNull(router)
        assertEquals(2, router!!.pendingMessageCount())

        viewModel.deleteConversationWithUndo(otherPeerID, "bob")
        awaitRealIo { viewModel.deletionNotice.value != null }
        assertTrue(viewModel.deletionNotice.value is ConversationDeletionNotice.Deleted)
        assertEquals(1, router.pendingMessageCount())
    }

    @Test
    fun `opening chat B via showPrivateChatSheet while chat A is open clears current peer when B closes`() =
        runTest(dispatcher) {
            viewModel.showPrivateChatSheet(previousPeerID)
            viewModel.startPrivateChat(previousPeerID)
            runCurrent()

            // Simulates notification intent switching directly to chat B while chat A is open.
            viewModel.showPrivateChatSheet(otherPeerID)
            viewModel.startPrivateChat(otherPeerID)
            runCurrent()

            // Disposing stale chat A must not clear newly opened chat B.
            viewModel.endPrivateChatIfShowing(previousPeerID)
            assertEquals(otherPeerID, viewModel.privateChatSheetPeer.value)
            assertEquals(otherPeerID, viewModel.selectedPrivateChatPeer.value)

            // Closing chat B must clear both sheetPeer and notificationManager current peer.
            viewModel.endPrivateChatIfShowing(otherPeerID)
            assertEquals(null, viewModel.privateChatSheetPeer.value)
            assertEquals(null, viewModel.selectedPrivateChatPeer.value)
            val notificationManager = notificationConstruction.constructed().single()
            verify(notificationManager).setCurrentPrivateChatPeer(null)
        }

    @Test
    fun `startPrivateChat without prior showPrivateChatSheet syncs sheetPeer so closing clears current peer`() =
        runTest(dispatcher) {
            viewModel.startPrivateChat(otherPeerID)
            runCurrent()
            assertEquals(otherPeerID, viewModel.privateChatSheetPeer.value)

            viewModel.endPrivateChatIfShowing(otherPeerID)
            assertNull(viewModel.privateChatSheetPeer.value)
            assertNull(viewModel.selectedPrivateChatPeer.value)
            val notificationManager = notificationConstruction.constructed().single()
            verify(notificationManager).setCurrentPrivateChatPeer(null)
        }

    @Test
    fun `startPrivateChat for restored blocked peer without sheetPeer still triggers close callback`() =
        runTest(dispatcher) {
            var closedConversationID: String? = null
            val sessionField = ChatViewModel::class.java.getDeclaredField("privateChatSession").apply {
                isAccessible = true
            }
            val privateChatSession = sessionField.get(viewModel) as com.bitchat.android.chat.session.PrivateChatSession
            privateChatSession.onClosePrivateChat = { closedConversationID = it }

            viewModel.startPrivateChat(blockedPeerID)
            runCurrent()

            assertEquals(blockedPeerID, closedConversationID)
            assertNull(viewModel.privateChatSheetPeer.value)
            assertNull(viewModel.selectedPrivateChatPeer.value)
        }

    @Test
    fun `a chat opens only once its whole history is loaded`() = runTest(dispatcher) {
        repeat(5) { index ->
            conversationRepository.upsertMessage(
                conversationID = otherPeerID,
                aliases = setOf(otherPeerID),
                displayName = "alice",
                message = BitchatMessage(
                    id = "history-$index",
                    sender = "alice",
                    content = "message $index",
                    timestamp = Date(1_000L * index),
                    isPrivate = true,
                    senderPeerID = otherPeerID
                ),
                isRead = true
            )
        }
        val order = mutableListOf<String>()
        privateChatSession().onNavigateToPrivateChat = { order += "open" }

        viewModel.showPrivateChatSheet(
            otherPeerID,
            onOpening = { order += "history:${viewModel.privateChats.value[otherPeerID]?.size}" }
        )
        awaitRealIo { order.size == 2 }

        assertEquals(listOf("history:5", "open"), order)
    }

    @Test
    fun `a chat counts as loaded from its opening until it is closed`() = runTest(dispatcher) {
        repeat(3) { index ->
            conversationRepository.upsertMessage(
                conversationID = otherPeerID,
                aliases = setOf(otherPeerID),
                displayName = "alice",
                message = BitchatMessage(
                    id = "loaded-$index",
                    sender = "alice",
                    content = "message $index",
                    timestamp = Date(1_000L * index),
                    isPrivate = true,
                    senderPeerID = otherPeerID
                ),
                isRead = true
            )
        }
        var opened = false
        privateChatSession().onNavigateToPrivateChat = { opened = true }
        assertNull(viewModel.loadedConversationID.value)

        viewModel.showPrivateChatSheet(otherPeerID)
        awaitRealIo { opened }
        viewModel.startPrivateChat(otherPeerID)
        awaitRealIo { viewModel.selectedPrivateChatPeer.value == otherPeerID }

        assertEquals(otherPeerID, viewModel.loadedConversationID.value)
        assertEquals(3, viewModel.privateChats.value[otherPeerID]?.size)

        viewModel.endPrivateChatIfShowing(otherPeerID)

        assertNull(viewModel.loadedConversationID.value)
        assertEquals("only the latest stays in memory", 1, viewModel.privateChats.value[otherPeerID]?.size)
    }

    @Test
    fun `a covered chat becomes active again, and the one above lets go of its history`() =
        runTest(dispatcher) {
            listOf(previousPeerID, otherPeerID).forEach { peerID ->
                repeat(3) { index ->
                    conversationRepository.upsertMessage(
                        conversationID = peerID,
                        aliases = setOf(peerID),
                        displayName = "alice",
                        message = BitchatMessage(
                            id = "$peerID-$index",
                            sender = "alice",
                            content = "message $index",
                            timestamp = Date(1_000L * index),
                            isPrivate = true,
                            senderPeerID = peerID
                        ),
                        isRead = true
                    )
                }
            }
            viewModel.startPrivateChat(previousPeerID)
            awaitRealIo { viewModel.loadedConversationID.value == previousPeerID }
            viewModel.startPrivateChat(otherPeerID)
            awaitRealIo { viewModel.loadedConversationID.value == otherPeerID }

            // Back to a page of the first chat. The chat above it goes once it has slid out.
            launch { viewModel.resumePrivateChat(previousPeerID) }
            awaitRealIo { viewModel.selectedPrivateChatPeer.value == previousPeerID }
            viewModel.endPrivateChatIfShowing(otherPeerID)
            runCurrent()

            assertEquals(previousPeerID, viewModel.selectedPrivateChatPeer.value)
            assertEquals(previousPeerID, viewModel.privateChatSheetPeer.value)
            assertEquals(previousPeerID, viewModel.loadedConversationID.value)
            assertEquals(3, viewModel.privateChats.value[previousPeerID]?.size)
            assertEquals(1, AppStateStore.privateMessages.value[otherPeerID]?.size)
        }

    @Test
    fun `shared media holds what is on this phone, stored or only in memory, the latest first`() =
        runTest(dispatcher) {
            val stored = File(application.cacheDir, "stored.jpg").apply { writeBytes(ByteArray(3)) }
            val live = File(application.cacheDir, "live.pdf").apply { writeBytes(ByteArray(5)) }
            fun media(id: String, path: String, type: BitchatMessageType) = BitchatMessage(
                id = id,
                sender = "alice",
                content = path,
                type = type,
                timestamp = Date(1_000L),
                isPrivate = true,
                senderPeerID = otherPeerID
            )
            listOf(
                media("stored", stored.path, BitchatMessageType.Image),
                media("deleted", File(application.cacheDir, "deleted.jpg").path, BitchatMessageType.Image)
            ).forEach {
                conversationRepository.upsertMessage(
                    conversationID = otherPeerID,
                    aliases = setOf(otherPeerID),
                    displayName = "alice",
                    message = it,
                    isRead = true
                )
            }
            AppStateStore.addPrivateMessage(otherPeerID, media("live", live.path, BitchatMessageType.File))

            val shared = viewModel.sharedMedia(otherPeerID)

            assertEquals(listOf("live", "stored"), shared.map { it.messageID })
            assertEquals(listOf<Long?>(5, 3), shared.map { it.size })
            assertEquals(listOf(false, true), shared.map { it.isPhoto })
        }

    @Test
    fun `tapping a chat twice while it loads opens it once with its whole history`() =
        runTest(dispatcher) {
            repeat(5) { index ->
                conversationRepository.upsertMessage(
                    conversationID = otherPeerID,
                    aliases = setOf(otherPeerID),
                    displayName = "alice",
                    message = BitchatMessage(
                        id = "double-$index",
                        sender = "alice",
                        content = "message $index",
                        timestamp = Date(1_000L * index),
                        isPrivate = true,
                        senderPeerID = otherPeerID
                    ),
                    isRead = true
                )
            }
            val opened = mutableListOf<Int?>()
            privateChatSession().onNavigateToPrivateChat = {
                opened += AppStateStore.privateMessages.value[otherPeerID]?.size
            }

            viewModel.showPrivateChatSheet(otherPeerID)
            viewModel.showPrivateChatSheet(otherPeerID)
            awaitRealIo { opened.isNotEmpty() }
            repeat(20) { runCurrent(); Thread.sleep(5) }

            assertEquals(listOf<Int?>(5), opened)
            assertEquals(5, AppStateStore.privateMessages.value[otherPeerID]?.size)
        }

    @Test
    fun `a chat replaced by another while loading never opens`() = runTest(dispatcher) {
        val opened = mutableListOf<String>()
        privateChatSession().onNavigateToPrivateChat = { opened += it }

        viewModel.showPrivateChatSheet(previousPeerID)
        viewModel.showPrivateChatSheet(otherPeerID)
        awaitRealIo { opened.isNotEmpty() }

        assertEquals(listOf(otherPeerID), opened)
    }

    @Test
    fun `retrying a failed message sends the same message again instead of a copy`() = runTest(dispatcher) {
        val failed = BitchatMessage(
            id = "failed-1",
            sender = "me",
            content = "try again",
            timestamp = Date(1_000L),
            isPrivate = true,
            senderPeerID = "aaaaaaaaaaaaaaaa",
            deliveryStatus = DeliveryStatus.Failed("timeout")
        )
        AppStateStore.addPrivateMessage(otherPeerID, failed)
        viewModel.startPrivateChat(otherPeerID)
        awaitRealIo { viewModel.privateChats.value[otherPeerID] != null }

        viewModel.retryFailedMessage(failed, otherPeerID)
        runCurrent()

        assertEquals(
            listOf("failed-1"),
            AppStateStore.privateThread(otherPeerID).map { it.id }
        )
        assertEquals(
            DeliveryStatus.Sending,
            AppStateStore.privateThread(otherPeerID).single().deliveryStatus
        )
        assertEquals(1, MessageRouter.tryGetInstance()?.pendingMessageCount())
    }

    @Test
    fun `a retry does nothing if the message arrived after the screen was drawn`() = runTest(dispatcher) {
        val shown = failedMessage("late-1")
        AppStateStore.addPrivateMessage(otherPeerID, shown.copy(deliveryStatus = DeliveryStatus.Sent))
        AppStateStore.updatePrivateMessageStatus("late-1", DeliveryStatus.Delivered("bob", Date(2_000L)))
        viewModel.startPrivateChat(otherPeerID)
        awaitRealIo { viewModel.privateChats.value[otherPeerID] != null }

        viewModel.retryFailedMessage(shown, otherPeerID)
        runCurrent()

        assertTrue(
            AppStateStore.privateThread(otherPeerID).single().deliveryStatus is DeliveryStatus.Delivered
        )
        assertEquals(0, MessageRouter.tryGetInstance()?.pendingMessageCount() ?: 0)
    }

    @Test
    fun `tapping retry twice sends the message once`() = runTest(dispatcher) {
        val failed = failedMessage("twice-1")
        AppStateStore.addPrivateMessage(otherPeerID, failed)

        assertTrue(AppStateStore.claimFailedPrivateMessage("twice-1"))
        assertFalse(AppStateStore.claimFailedPrivateMessage("twice-1"))
        viewModel.retryFailedMessage(failed, otherPeerID)
        runCurrent()

        assertEquals(0, MessageRouter.tryGetInstance()?.pendingMessageCount() ?: 0)
    }

    @Test
    fun `a failed SOS is never sent again as plain text`() = runTest(dispatcher) {
        val group = GroupIds.peerID(ByteArray(16) { 7 })
        val sos = failedMessage("sos-1").copy(content = CrewCheckInStatus.SOS.fallbackText(80))
        AppStateStore.addPrivateMessage(group, sos)

        viewModel.retryFailedMessage(sos, group)
        runCurrent()

        assertTrue(AppStateStore.privateThread(group).single().deliveryStatus is DeliveryStatus.Failed)
        // The same words to one person are no check-in.
        assertTrue(MessageSender.isCrewCheckIn(sos, group))
        assertFalse(MessageSender.isCrewCheckIn(sos, otherPeerID))
    }

    @Test
    fun `a chat still being opened does not appear after the user went elsewhere`() = runTest(dispatcher) {
        val opened = mutableListOf<String>()
        privateChatSession().onNavigateToPrivateChat = { opened += it }

        viewModel.showPrivateChatSheet(previousPeerID, onOpening = { opened += "opening" })
        viewModel.cancelPendingChatOpen()
        assertNull(viewModel.privateChatSheetPeer.value)
        // Gives the cancelled one every chance to finish first.
        viewModel.showPrivateChatSheet(otherPeerID)
        awaitRealIo { opened.isNotEmpty() }
        repeat(20) { runCurrent(); Thread.sleep(5) }

        assertEquals(listOf(otherPeerID), opened)
    }

    @Test
    fun `leaving while a msg command opens its chat keeps the public composer public`() =
        runTest(dispatcher) {
            whenever(mesh.getPeerNicknames()).thenReturn(mapOf(otherPeerID to "fixture-otter"))
            val opened = mutableListOf<String>()
            privateChatSession().onNavigateToPrivateChat = { opened += it }

            // The chat is selected at once. Running the dispatcher here would let its history finish
            // loading on a fast machine, and then there is no opening left to cancel.
            viewModel.sendMessage("/msg fixture-otter")
            assertEquals(otherPeerID, viewModel.selectedPrivateChatPeer.value)
            viewModel.cancelPendingChatOpen()
            assertNull(viewModel.selectedPrivateChatPeer.value)
            assertNull(viewModel.privateChatSheetPeer.value)

            viewModel.sendMessage("hello everyone")
            runCurrent()
            repeat(20) { runCurrent(); Thread.sleep(5) }

            verify(mesh).sendMessage(eq("hello everyone"), any(), anyOrNull(), any())
            assertEquals(emptyList<String>(), sentTextIn(otherPeerID))
            assertEquals(emptyList<String>(), opened)
        }

    @Test
    fun `undo brings a deleted chat back and is only offered for a while`() = runTest(dispatcher) {
        val message = failedMessage("undo-1").copy(deliveryStatus = DeliveryStatus.Sent)
        AppStateStore.addPrivateMessage(otherPeerID, message)

        viewModel.deleteConversationWithUndo(otherPeerID, "bob")
        awaitRealIo { viewModel.deletionNotice.value != null }
        assertTrue(AppStateStore.privateThread(otherPeerID).isEmpty())
        viewModel.undoConversationDeletion(
            viewModel.deletionNotice.value as ConversationDeletionNotice.Deleted
        )
        awaitRealIo { AppStateStore.privateThread(otherPeerID).isNotEmpty() }
        assertEquals(listOf("undo-1"), AppStateStore.privateThread(otherPeerID).map { it.id })
        assertNull(viewModel.deletionNotice.value)

        viewModel.deleteConversationWithUndo(otherPeerID, "bob")
        awaitRealIo { viewModel.deletionNotice.value != null }
        advanceTimeBy(ConversationDirectory.UNDO_TIMEOUT_MS - 1)
        assertNotNull(viewModel.deletionNotice.value)
        advanceTimeBy(2)
        assertNull(viewModel.deletionNotice.value)
    }

    private fun failedMessage(id: String) = BitchatMessage(
        id = id,
        sender = "me",
        content = "try again",
        timestamp = Date(1_000L),
        isPrivate = true,
        senderPeerID = "aaaaaaaaaaaaaaaa",
        deliveryStatus = DeliveryStatus.Failed("timeout")
    )

    private fun privateChatSession(): com.bitchat.android.chat.session.PrivateChatSession =
        ChatViewModel::class.java.getDeclaredField("privateChatSession")
            .apply { isAccessible = true }
            .get(viewModel) as com.bitchat.android.chat.session.PrivateChatSession

    /** History is read on a real IO thread, which virtual time does not wait for. */
    private fun kotlinx.coroutines.test.TestScope.awaitRealIo(done: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!done() && System.nanoTime() < deadline) {
            runCurrent()
            Thread.sleep(5)
        }
    }

    private fun sentTextIn(conversationID: String): List<String> =
        AppStateStore.privateMessages.value[conversationID].orEmpty()
            .filter { !it.isAppNotice }
            .map { it.content }
}
