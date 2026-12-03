package com.bitchat.android.ui

import android.os.Build
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerFingerprintManager
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.TestMeshStores
import javax.inject.Provider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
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
    /** The mesh the identity holds, as the contact directory sees it. */
    private var liveMesh: MeshService? = null
    private val stores = TestMeshStores(RuntimeEnvironment.getApplication(), liveMesh = { liveMesh })
    private lateinit var state: ChatState
    private lateinit var manager: PrivateChatManager
    private val peerFingerprints = PeerFingerprintManager()

    @Before
    fun setUp() {
        state = ChatState(TestScope(), stores.appStateStore)
        manager = PrivateChatManager(
            state = state,
            messageManager = MessageManager(state, stores.appStateStore, stores.contactDirectory),
            dataManager = DataManager(RuntimeEnvironment.getApplication()),
            noiseSessionDelegate = mock(),
            contactDirectory = stores.contactDirectory,
            appStateStore = stores.appStateStore,
            favorites = Provider { stores.favorites },
            peerFingerprints = peerFingerprints,
        )
    }

    @Test
    fun `blocking the peer of the open chat closes it when the chat is open under its contact id`() {
        val noiseKey = ByteArray(32) { 5 }
        val meshPeerID = ContactIdentityResolver.peerIdForNoiseKey(noiseKey)
        val conversationID = ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey)
        peerFingerprints.storeFingerprintForPeer(meshPeerID, noiseKey)
        val meshService = mock<MeshService>()
        whenever(meshService.getPeerNicknames()).thenReturn(mapOf(meshPeerID to "alice"))
        whenever(meshService.getPeerInfo(meshPeerID)).thenReturn(
            PeerInfo(
                id = meshPeerID,
                nickname = "alice",
                isConnected = true,
                isDirectConnection = true,
                noisePublicKey = noiseKey,
                signingPublicKey = null,
                isVerifiedNickname = false,
                lastSeen = 0,
            )
        )
        // The directory knows the peer's Noise key from the mesh, as in the running app.
        stores.contactDirectory.initialize(RuntimeEnvironment.getApplication())
        liveMesh = meshService
        state.setSelectedPrivateChatPeer(conversationID)

        assertTrue(manager.blockPeerByNickname("alice", meshService))

        assertEquals(null, state.getSelectedPrivateChatPeerValue())
    }

    @Test
    fun `blocking someone else leaves the open chat open`() {
        val noiseKey = ByteArray(32) { 5 }
        val otherKey = ByteArray(32) { 6 }
        val otherPeerID = ContactIdentityResolver.peerIdForNoiseKey(otherKey)
        val conversationID = ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey)
        peerFingerprints.storeFingerprintForPeer(otherPeerID, otherKey)
        val meshService = mock<MeshService>()
        whenever(meshService.getPeerNicknames()).thenReturn(mapOf(otherPeerID to "carol"))
        state.setSelectedPrivateChatPeer(conversationID)

        assertTrue(manager.blockPeerByNickname("carol", meshService))

        assertEquals(conversationID, state.getSelectedPrivateChatPeerValue())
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
            messageManager = MessageManager(state, stores.appStateStore, stores.contactDirectory),
            dataManager = DataManager(RuntimeEnvironment.getApplication()),
            noiseSessionDelegate = mock(),
            trackUnreadMessages = false,
            contactDirectory = stores.contactDirectory,
            appStateStore = stores.appStateStore,
            favorites = Provider { stores.favorites },
            peerFingerprints = PeerFingerprintManager(),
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

        assertEquals(listOf(message), stores.appStateStore.privateMessages.value["nostr_background"])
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
            messageManager = MessageManager(state, stores.appStateStore, stores.contactDirectory),
            dataManager = DataManager(RuntimeEnvironment.getApplication()),
            noiseSessionDelegate = mock(),
            hasReadReceiptBeenSent = { it == oldMessage.id },
            contactDirectory = stores.contactDirectory,
            appStateStore = stores.appStateStore,
            favorites = Provider { stores.favorites },
            peerFingerprints = PeerFingerprintManager(),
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
}
