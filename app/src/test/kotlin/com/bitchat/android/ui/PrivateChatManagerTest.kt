package com.bitchat.android.ui

import android.os.Build
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerFingerprintManager
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.InMemoryConversationStorageCipher
import com.bitchat.android.services.MessageOutboxStore
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.sync.GossipSyncManager
import java.io.File
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class PrivateChatManagerTest {
    private lateinit var state: ChatState
    private lateinit var dataManager: DataManager
    private lateinit var manager: PrivateChatManager

    @Before
    fun setUp() {
        AppStateStore.clear()
        state = ChatState(TestScope())
        dataManager = DataManager(RuntimeEnvironment.getApplication())
        manager = PrivateChatManager(
            state = state,
            messageManager = MessageManager(state),
            dataManager = dataManager,
            noiseSessionDelegate = mock()
        )
    }

    @After
    fun tearDown() {
        MessageRouter.resetForTesting()
        MessageRouter.disableSchedulerForTesting = false
        PeerFingerprintManager.getInstance().clearAllFingerprints()
        DataManager(RuntimeEnvironment.getApplication()).clearAllData()
        AppStateStore.clear()
    }

    @Test
    fun `nostr message is stored after sender alias canonicalizes to contact id`() {
        val conversationID =
            ContactIdentityResolver.contactConversationIdForNoiseKey(ByteArray(32) { 7 })
        val message = BitchatMessage(
            id = "nostr-message",
            sender = "alice",
            content = "hello over nostr",
            timestamp = Date(1),
            isPrivate = true,
            senderPeerID = conversationID
        )

        manager.handleIncomingPrivateMessage(
            message = message,
            suppressUnread = false,
            origin = PrivateMessageOrigin.NOSTR
        )

        assertEquals(listOf(message), state.getPrivateChatsValue()[conversationID])
    }

    @Test
    fun `headless Nostr processing stores messages without retaining UI unread work`() {
        val headlessManager = PrivateChatManager(
            state = state,
            messageManager = MessageManager(state),
            dataManager = DataManager(RuntimeEnvironment.getApplication()),
            noiseSessionDelegate = mock(),
            trackUnreadMessages = false
        )
        val message = BitchatMessage(
            id = "background-nostr-message",
            sender = "alice",
            content = "background",
            timestamp = Date(1),
            isPrivate = true,
            senderPeerID = "nostr_background"
        )

        headlessManager.handleIncomingPrivateMessage(
            message = message,
            suppressUnread = false,
            origin = PrivateMessageOrigin.NOSTR
        )

        assertEquals(listOf(message), AppStateStore.privateMessages.value["nostr_background"])
        assertTrue(state.getUnreadPrivateMessagesValue().isEmpty())
    }

    @Test
    fun `canonical conversation sends read receipt through live mesh peer id`() {
        val noiseKey = ByteArray(32) { 9 }
        val meshPeerID = ContactIdentityResolver.peerIdForNoiseKey(noiseKey)
        val conversationID = ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey)
        val message = BitchatMessage(
            id = "mesh-message",
            sender = "alice",
            content = "hello over mesh",
            timestamp = Date(1),
            isPrivate = true,
            senderPeerID = meshPeerID
        )
        val meshService = mock<MeshService>()
        val peerInfo = PeerInfo(
            id = meshPeerID,
            nickname = "alice",
            isConnected = true,
            isDirectConnection = true,
            noisePublicKey = noiseKey,
            signingPublicKey = null,
            isVerifiedNickname = false,
            lastSeen = System.currentTimeMillis()
        )
        state.setNickname("bob")
        state.setPrivateChats(mapOf(conversationID to listOf(message)))
        whenever(meshService.getPeerInfo(meshPeerID)).thenReturn(peerInfo)
        whenever(meshService.hasEstablishedSession(meshPeerID)).thenReturn(true)

        manager.sendReadReceiptsForPeer(
            conversationID = conversationID,
            meshPeerID = meshPeerID,
            meshService = meshService
        )

        verify(meshService).sendReadReceipt(message.id, meshPeerID, "bob")
    }

    @Test
    fun `opening canonical unread conversation clears all source aliases`() {
        val canonicalID = "contact_alice"
        val nostrAlias = "nostr_0123456789abcdef"
        val meshAlias = "0123456789abcdef"
        val unrelatedConversation = "other-contact"
        val meshService = mock<MeshService>()
        state.setUnreadPrivateMessages(
            setOf(canonicalID, nostrAlias, meshAlias, unrelatedConversation)
        )

        manager.startPrivateChat(
            peerID = canonicalID,
            meshService = meshService,
            unreadAliases = setOf(canonicalID, nostrAlias, meshAlias)
        )

        assertEquals(
            setOf(unrelatedConversation),
            state.getUnreadPrivateMessagesValue()
        )
    }

    @Test
    fun `opening chat skips messages whose receipt send already completed`() {
        val noiseKey = ByteArray(32) { 8 }
        val meshPeerID = ContactIdentityResolver.peerIdForNoiseKey(noiseKey)
        val conversationID = ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey)
        val oldMessage = BitchatMessage(
            id = "already-read",
            sender = "alice",
            content = "old",
            timestamp = Date(1),
            isPrivate = true,
            senderPeerID = meshPeerID
        )
        val unreadMessage = oldMessage.copy(
            id = "still-unread",
            content = "new",
            timestamp = Date(2)
        )
        val meshService = mock<MeshService>()
        manager = PrivateChatManager(
            state = state,
            messageManager = MessageManager(state),
            dataManager = DataManager(RuntimeEnvironment.getApplication()),
            noiseSessionDelegate = mock(),
            hasReadReceiptBeenSent = { it == oldMessage.id }
        )
        state.setNickname("bob")
        state.setPrivateChats(mapOf(conversationID to listOf(oldMessage, unreadMessage)))
        whenever(meshService.getPeerInfo(meshPeerID)).thenReturn(
            PeerInfo(
                id = meshPeerID,
                nickname = "alice",
                isConnected = true,
                isDirectConnection = true,
                noisePublicKey = noiseKey,
                signingPublicKey = null,
                isVerifiedNickname = false,
                lastSeen = System.currentTimeMillis()
            )
        )
        whenever(meshService.hasEstablishedSession(meshPeerID)).thenReturn(true)

        manager.sendReadReceiptsForPeer(conversationID, meshPeerID, meshService)

        verify(meshService, never()).sendReadReceipt(oldMessage.id, meshPeerID, "bob")
        verify(meshService).sendReadReceipt(unreadMessage.id, meshPeerID, "bob")
    }

    @Test
    fun `canonical conversation send does not require resolved nickname`() {
        val conversationID =
            ContactIdentityResolver.contactConversationIdForNoiseKey(ByteArray(32) { 4 })
        var callbackInvoked = false

        manager.sendPrivateMessage(
            content = "hello",
            peerID = conversationID,
            recipientNickname = null,
            senderNickname = "bob",
            myPeerID = "self"
        ) { content, recipientID, nickname, _ ->
            callbackInvoked = true
            assertEquals("hello", content)
            assertEquals(conversationID, recipientID)
            assertEquals("", nickname)
        }

        assertTrue(callbackInvoked)
        assertEquals(
            "hello",
            state.getPrivateChatsValue()[conversationID]?.single()?.content
        )
    }

    @Test
    fun `blockPeer cancels pending outbox messages for blocked peer while preserving other peers`() {
        val app = RuntimeEnvironment.getApplication()
        val blockedKey = ByteArray(32) { 0x31 }
        val otherKey = ByteArray(32) { 0x32 }
        val blockedPeerID = ContactIdentityResolver.peerIdForNoiseKey(blockedKey)
        val otherPeerID = ContactIdentityResolver.peerIdForNoiseKey(otherKey)

        val meshService = mock<MeshService>()
        whenever(meshService.myPeerID).thenReturn("1111222233334444")
        whenever(meshService.getPeerNicknames()).thenReturn(mapOf(blockedPeerID to "mallory", otherPeerID to "alice"))
        whenever(meshService.getPeerInfo(blockedPeerID)).thenReturn(
            PeerInfo(
                id = blockedPeerID,
                nickname = "mallory",
                isConnected = false,
                isDirectConnection = false,
                noisePublicKey = blockedKey,
                signingPublicKey = null,
                isVerifiedNickname = false,
                lastSeen = System.currentTimeMillis()
            )
        )
        whenever(meshService.getPeerInfo(otherPeerID)).thenReturn(
            PeerInfo(
                id = otherPeerID,
                nickname = "alice",
                isConnected = false,
                isDirectConnection = false,
                noisePublicKey = otherKey,
                signingPublicKey = null,
                isVerifiedNickname = false,
                lastSeen = System.currentTimeMillis()
            )
        )
        PeerFingerprintManager.getInstance().storeFingerprintForPeer(blockedPeerID, blockedKey)

        val outboxFile = File(app.cacheDir, "pcm-block-outbox-${UUID.randomUUID()}.sealed")
        try {
            MessageRouter.disableSchedulerForTesting = true
            MessageRouter.resetForTesting()
            MessageRouter.outboxStoreFactory = {
                MessageOutboxStore(outboxFile, InMemoryConversationStorageCipher())
            }
            val router = MessageRouter.getInstance(app, meshService)
            assertEquals(
                MessageRouter.RouteResult.QUEUED,
                router.sendPrivate("queued to mallory", blockedPeerID, "mallory", "msg-mallory")
            )
            assertEquals(
                MessageRouter.RouteResult.QUEUED,
                router.sendPrivate("queued to alice", otherPeerID, "alice", "msg-alice")
            )
            assertEquals(2, router.pendingMessageCount())

            assertTrue(manager.blockPeer(blockedPeerID, meshService))
            assertEquals(1, router.pendingMessageCount())
        } finally {
            outboxFile.delete()
            File(outboxFile.path + ".tmp").delete()
        }
    }

    @Test
    fun `blockPeer and unblockPeer resolve offline contact conversation ID symmetrically and purge 16-hex gossip`() {
        val offlineKey = ByteArray(32) { 0x44 }
        val fingerprint = ContactIdentityResolver.fingerprintHex(offlineKey)
        val deterministicPeerID = ContactIdentityResolver.peerIdForNoiseKey(offlineKey)
        val contactID = ContactIdentityResolver.contactConversationIdForNoiseKey(offlineKey)

        val meshService = mock<MeshService>()
        whenever(meshService.myPeerID).thenReturn("1111222233334444")
        whenever(meshService.getPeerNicknames()).thenReturn(emptyMap())
        whenever(meshService.getPeerInfo(contactID)).thenReturn(null)

        val gossip = mock<GossipSyncManager>()
        MeshServiceHolder.setGossipManager(gossip) { it }
        try {
            // Peer is offline (no entry in PeerFingerprintManager or live mesh).
            assertTrue(manager.blockPeer(contactID, meshService))
            assertTrue(dataManager.isUserBlocked(fingerprint))
            verify(gossip).removePublicMessagesFrom(contactID)
            verify(gossip).removePublicMessagesFrom(deterministicPeerID)

            // Unblocking the same offline contact_<fp> MUST resolve the fingerprint symmetrically.
            assertTrue(manager.unblockPeer(contactID, meshService))
            assertFalse(dataManager.isUserBlocked(fingerprint))
        } finally {
            MeshServiceHolder.clear()
        }
    }
}
