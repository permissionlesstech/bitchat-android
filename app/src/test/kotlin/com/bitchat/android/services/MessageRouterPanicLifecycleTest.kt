package com.bitchat.android.services

import android.app.Application
import android.content.Context
import android.os.Build
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.mesh.UnifiedMeshService
import com.bitchat.android.nostr.NostrTransport
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.ui.ChatState
import com.bitchat.android.ui.ChatViewModel
import com.bitchat.android.ui.DataManager
import com.bitchat.android.ui.GeohashViewModel
import com.bitchat.android.ui.MessageManager
import com.bitchat.android.ui.NotificationManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class MessageRouterPanicLifecycleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val oldPeerID = "1111222233334444"
    private val freshPeerID = "9999888877776666"
    private val remotePeerID = "aaaabbbbccccdddd"

    private lateinit var application: Application
    private lateinit var outboxFile: File
    private lateinit var cipher: InMemoryConversationStorageCipher
    private val constructionStubs = mutableListOf<MockedConstruction<*>>()

    @Before
    fun setUp() {
        application = RuntimeEnvironment.getApplication()
        AppStateStore.clear()
        MeshServiceHolder.clear()

        val prefs = application.getSharedPreferences(
            "message-router-panic-test-${UUID.randomUUID()}",
            Context.MODE_PRIVATE
        )
        val identityManager = SecureIdentityStateManager(prefs, testOnly = true)
        ContactDirectory.identityManagerProvider = { identityManager }

        outboxFile = File(tempFolder.root, "message_outbox/outbox.sealed")
        cipher = InMemoryConversationStorageCipher()

        MessageRouter.disableSchedulerForTesting = false
        MessageRouter.resetForTesting()
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, cipher) }
    }

    @After
    fun tearDown() {
        MessageRouter.resetForTesting()
        MessageRouter.disableSchedulerForTesting = false
        ContactDirectory.identityManagerProvider = { SecureIdentityStateManager(it) }
        MeshServiceHolder.clear()
        constructionStubs.forEach { it.close() }
        constructionStubs.clear()
        AppStateStore.clear()
        DataManager(application).clearAllData()
    }

    @Test
    fun `panicClear stops scheduler and clears senderPeerID then rebind updates mesh and NostrTransport`() {
        val oldMesh = mockMesh(oldPeerID, remoteReady = false)
        ContactDirectory.initialize(application) { oldMesh }

        val router = MessageRouter.getInstance(application, oldMesh)
        assertEquals(oldPeerID, NostrTransport.getInstance(application).senderPeerID)
        assertTrue(router.isSchedulerRunning)

        // Enqueue a pre-panic DM so outbox is persisted on disk.
        assertEquals(
            MessageRouter.RouteResult.QUEUED,
            router.sendPrivate("pre-panic secret", remotePeerID, "remote", "msg-old")
        )
        router.flushPersistenceForTesting()
        assertTrue(outboxFile.exists())

        // Panic clear wipes disk, stops outbox scheduler, and clears pre-panic senderPeerID.
        assertTrue(MessageRouter.panicClear(application))
        assertEquals(0, router.pendingMessageCount())
        assertFalse(outboxFile.exists())
        assertFalse(router.isSchedulerRunning)
        assertEquals("", NostrTransport.getInstance(application).senderPeerID)

        // Rebind to fresh post-panic MeshService with fresh identity.
        val freshMesh = mockMesh(freshPeerID, remoteReady = true)
        ContactDirectory.initialize(application) { freshMesh }
        val rebound = MessageRouter.getInstance(application, freshMesh)

        assertSame(router, rebound)
        assertEquals(freshPeerID, NostrTransport.getInstance(application).senderPeerID)
        assertTrue(rebound.isSchedulerRunning)

        // Sending a DM now routes over freshMesh and never touches the dead pre-panic mesh.
        assertEquals(
            MessageRouter.RouteResult.MESH,
            rebound.sendPrivate("post-panic hello", remotePeerID, "remote", "msg-new")
        )
        verify(freshMesh, times(1)).sendPrivateMessage("post-panic hello", remotePeerID, "remote", "msg-new")
        verify(oldMesh, never()).sendPrivateMessage(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `ChatViewModel recreateMeshServiceAfterPanic rebinds MessageRouter and NostrTransport to fresh identity`() {
        val mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val oldBluetooth = mock<BluetoothMeshService>()
            val oldUnified = mockMesh(oldPeerID, remoteReady = false)

            constructionStubs += Mockito.mockConstruction(SecureIdentityStateManager::class.java)
            constructionStubs += Mockito.mockConstruction(NotificationManager::class.java)
            SeenMessageStore.getInstance(application)

            val viewModel = ChatViewModel(application, oldBluetooth, oldUnified)
            assertEquals(oldPeerID, NostrTransport.getInstance(application).senderPeerID)

            // Simulate panicClear having stopped scheduler and cleared senderPeerID.
            assertTrue(MessageRouter.panicClear(application))
            assertEquals("", NostrTransport.getInstance(application).senderPeerID)

            // Stub construction of the fresh post-panic mesh services returned by MeshServiceHolder.
            var createdFreshUnified: UnifiedMeshService? = null
            constructionStubs += Mockito.mockConstruction(BluetoothMeshService::class.java) { mock, _ ->
                whenever(mock.myPeerID).thenReturn(freshPeerID)
                whenever(mock.isReusable()).thenReturn(true)
            }
            constructionStubs += Mockito.mockConstruction(UnifiedMeshService::class.java) { mock, _ ->
                whenever(mock.myPeerID).thenReturn(freshPeerID)
                whenever(mock.getPeerNicknames()).thenReturn(mapOf(remotePeerID to "remote"))
                whenever(mock.getPeerInfo(remotePeerID)).thenReturn(connectedPeerInfo(remotePeerID))
                whenever(mock.hasEstablishedSession(remotePeerID)).thenReturn(true)
                createdFreshUnified = mock
            }

            // Invoke ChatViewModel's private recreateMeshServiceAfterPanic() directly to verify
            // exact post-panic rebinding order without mocking away the ViewModel method itself.
            val recreate = ChatViewModel::class.java.getDeclaredMethod("recreateMeshServiceAfterPanic")
            recreate.isAccessible = true
            recreate.invoke(viewModel)

            val freshUnified = requireNotNull(createdFreshUnified)
            val router = requireNotNull(MessageRouter.tryGetInstance())
            assertEquals(freshPeerID, NostrTransport.getInstance(application).senderPeerID)
            assertTrue(router.isSchedulerRunning)
            assertTrue(router.onMessageExpired != null)

            // Confirm router dispatches through the fresh post-panic UnifiedMeshService.
            assertEquals(
                MessageRouter.RouteResult.MESH,
                router.sendPrivate("fresh dm", remotePeerID, "remote", "msg-fresh")
            )
            verify(freshUnified, times(1)).sendPrivateMessage("fresh dm", remotePeerID, "remote", "msg-fresh")
            verify(oldUnified, never()).sendPrivateMessage(any(), any(), any(), anyOrNull())

            // Clearing the ViewModel must detach its onMessageExpired callback so it is not leaked.
            val onCleared = ChatViewModel::class.java.getDeclaredMethod("onCleared")
            onCleared.isAccessible = true
            onCleared.invoke(viewModel)
            assertTrue("onCleared must detach MessageRouter.onMessageExpired", router.onMessageExpired == null)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `panicClear clears NostrTransport even when MessageRouter was never instantiated`() {
        MessageRouter.resetForTesting()
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, cipher) }
        assertTrue(MessageRouter.tryGetInstance() == null)

        val transport = NostrTransport.getInstance(application)
        transport.senderPeerID = oldPeerID
        assertEquals(oldPeerID, transport.senderPeerID)

        assertTrue(MessageRouter.panicClear(application))
        assertEquals("", transport.senderPeerID)
    }

    @Test
    fun `Nostr pubkey blocking methods cancel pending outbox entries for blocked sender`() {
        val mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val pubkeyGeo = "1111222233334444".repeat(4)
            val pubkeyBridged = "5555666677778888".repeat(4)
            val pubkeyPlace = "9999aaaabbbbcccc".repeat(4)
            val pubkeyKeep = "ddddeeeeffff0000".repeat(4)

            val aliasGeo = "nostr_${pubkeyGeo.take(16)}"
            val aliasBridged = "nostr_${pubkeyBridged.take(16)}"
            val aliasPlace = "nostr_${pubkeyPlace.take(16)}"
            val aliasKeep = "nostr_${pubkeyKeep.take(16)}"

            val oldBluetooth = mock<BluetoothMeshService>()
            val oldUnified = mockMesh(oldPeerID, remoteReady = false)
            ContactDirectory.initialize(application) { oldUnified }
            MessageRouter.disableSchedulerForTesting = true
            MessageRouter.resetForTesting()
            MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, cipher) }
            val router = MessageRouter.getInstance(application, oldUnified)

            // Enqueue pending outbox entries keyed by nostr_<pub16> aliases.
            assertEquals(MessageRouter.RouteResult.QUEUED, router.sendPrivate("geo-dm", aliasGeo, "g", "m-geo"))
            assertEquals(MessageRouter.RouteResult.QUEUED, router.sendPrivate("bridged-dm", aliasBridged, "b", "m-br"))
            assertEquals(MessageRouter.RouteResult.QUEUED, router.sendPrivate("place-dm", aliasPlace, "p", "m-pl"))
            assertEquals(MessageRouter.RouteResult.QUEUED, router.sendPrivate("keep-dm", aliasKeep, "k", "m-keep"))
            assertEquals(4, router.pendingMessageCount())

            // 1. GeohashViewModel.blockUserInGeohash cancels outbox for pubkeyGeo.
            val state = ChatState(TestScope(mainDispatcher))
            val geoVm = GeohashViewModel(
                application = application,
                state = state,
                messageManager = MessageManager(state),
                dataManager = DataManager(application),
                notificationManager = mock()
            )
            geoVm.blockUserInGeohash("geo-user", pubkeyGeo)
            assertEquals(3, router.pendingMessageCount())

            // 2. ChatViewModel.blockBridgedUser & blockPlaceFeedAuthor cancel their respective outbox entries.
            constructionStubs += Mockito.mockConstruction(SecureIdentityStateManager::class.java)
            constructionStubs += Mockito.mockConstruction(NotificationManager::class.java)
            SeenMessageStore.getInstance(application)
            val chatVm = ChatViewModel(application, oldBluetooth, oldUnified)

            chatVm.blockBridgedUser("bridged-user", pubkeyBridged)
            assertEquals(2, router.pendingMessageCount())

            chatVm.blockPlaceFeedAuthor(pubkeyPlace)
            assertEquals(1, router.pendingMessageCount())
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun mockMesh(peerId: String, remoteReady: Boolean): MeshService {
        val mesh: MeshService = mock()
        whenever(mesh.myPeerID).thenReturn(peerId)
        whenever(mesh.getPeerNicknames()).thenReturn(mapOf(remotePeerID to "remote"))
        if (remoteReady) {
            whenever(mesh.getPeerInfo(remotePeerID)).thenReturn(connectedPeerInfo(remotePeerID))
            whenever(mesh.hasEstablishedSession(remotePeerID)).thenReturn(true)
        } else {
            whenever(mesh.getPeerInfo(remotePeerID)).thenReturn(null)
            whenever(mesh.hasEstablishedSession(remotePeerID)).thenReturn(false)
        }
        return mesh
    }

    private fun connectedPeerInfo(peerId: String): PeerInfo = PeerInfo(
        id = peerId,
        nickname = "remote",
        isConnected = true,
        isDirectConnection = true,
        noisePublicKey = ByteArray(32) { 0x0B },
        signingPublicKey = ByteArray(32) { 0x0C },
        isVerifiedNickname = true,
        lastSeen = System.currentTimeMillis()
    )
}
