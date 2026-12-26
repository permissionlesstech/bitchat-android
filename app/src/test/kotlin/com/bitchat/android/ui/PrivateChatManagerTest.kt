package com.bitchat.android.ui

import android.content.Context
import android.os.Build
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerFingerprintManager
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.nostr.GeohashAliasRegistry
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.nostr.NostrPeerInteropStore
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.InMemoryConversationStorageCipher
import com.bitchat.android.services.MessageOutboxStore
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.sync.GossipSyncManager
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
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
import com.bitchat.android.services.DataManager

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
            noiseSessionDelegate = mock(),
            strings = EnglishStrings
        )
    }

    @After
    fun tearDown() {
        MessageRouter.resetForTesting()
        MessageRouter.disableSchedulerForTesting = false
        ContactDirectory.identityManagerProvider = { SecureIdentityStateManager(it) }
        runCatching { FavoritesPersistenceService.resetForTesting() }
        NostrPeerInteropStore.shared.resetForTesting()
        GeohashConversationRegistry.clear()
        GeohashAliasRegistry.clear()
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
            trackUnreadMessages = false,
            strings = EnglishStrings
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
        assertEquals(
            mapOf("nostr_background" to 1),
            AppStateStore.unreadPrivateMessageCounts.value
        )
    }

    @Test
    fun `headless durable Nostr processing counts incoming DM as unread in AppStateStore`() {
        val headlessManager = PrivateChatManager(
            state = state,
            messageManager = MessageManager(state),
            dataManager = DataManager(RuntimeEnvironment.getApplication()),
            noiseSessionDelegate = mock(),
            trackUnreadMessages = false,
            strings = EnglishStrings
        )
        val app = RuntimeEnvironment.getApplication()
        val dbName = "headless-nostr-${UUID.randomUUID()}.db"
        val repo = com.bitchat.android.services.ConversationRepository(
            context = app,
            databaseName = dbName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        AppStateStore.setConversationRepositoryForTest(repo)
        try {
            val message = BitchatMessage(
                id = "background-nostr-durable",
                sender = "alice",
                content = "hello over nostr",
                timestamp = Date(1),
                isPrivate = true,
                senderPeerID = "nostr_background_durable"
            )
            val admitted = kotlinx.coroutines.runBlocking {
                headlessManager.handleIncomingPrivateMessageDurably(
                    message = message,
                    suppressUnread = false,
                    origin = PrivateMessageOrigin.NOSTR
                )
            }
            assertTrue(admitted)
            assertTrue(state.getUnreadPrivateMessagesValue().isEmpty())
            assertEquals(
                mapOf("nostr_background_durable" to 1),
                AppStateStore.unreadPrivateMessageCounts.value
            )
        } finally {
            AppStateStore.setConversationRepositoryForTest(null)
            app.deleteDatabase(dbName)
        }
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
    fun `viewing canonical unread conversation clears all source aliases while pre-open start does not`() {
        val canonicalID = "contact_alice"
        val nostrAlias = "nostr_0123456789abcdef"
        val meshAlias = "0123456789abcdef"
        val unrelatedConversation = "other-contact"
        val meshService = mock<MeshService>()
        state.setUnreadPrivateMessages(
            setOf(canonicalID, nostrAlias, meshAlias, unrelatedConversation)
        )

        // Calling startPrivateChat alone (e.g. /msg or openGroup before screen shows)
        // must not mark unseen messages read if the navigation is later cancelled.
        manager.startPrivateChat(
            peerID = canonicalID,
            meshService = meshService,
            unreadAliases = setOf(canonicalID, nostrAlias, meshAlias)
        )
        assertEquals(
            setOf(canonicalID, nostrAlias, meshAlias, unrelatedConversation),
            state.getUnreadPrivateMessagesValue()
        )

        // Once the thread is actually viewed, all matching aliases clear.
        manager.onConversationViewed(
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
            hasReadReceiptBeenSent = { it == oldMessage.id },
            strings = EnglishStrings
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
    fun `blockPeer cancels outbox messages and removes public messages of blocked peer while preserving other peers`() {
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

        val blockedFingerprint = ContactIdentityResolver.fingerprintHex(blockedKey)
        AppStateStore.setConversationRepositoryForTest(null) {
            it.senderPeerID == blockedPeerID && dataManager.isUserBlocked(blockedFingerprint)
        }
        listOf(blockedPeerID, otherPeerID).forEach { peerID ->
            AppStateStore.addPublicMessage(
                BitchatMessage(sender = "x", content = peerID, timestamp = Date(), senderPeerID = peerID)
            )
        }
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
            assertEquals(
                listOf(otherPeerID),
                AppStateStore.publicMessages.value.mapNotNull { it.senderPeerID }
            )
        } finally {
            AppStateStore.setConversationRepositoryForTest(null)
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

    @Test
    fun `blocking from a screen leaves no notice in the chat`() {
        val contactID = ContactIdentityResolver.contactConversationIdForNoiseKey(ByteArray(32) { 0x46 })
        val meshService = mock<MeshService>()
        whenever(meshService.getPeerNicknames()).thenReturn(emptyMap())

        assertTrue(manager.blockPeer(contactID, meshService, announces = false))
        assertTrue(manager.isPeerBlocked(contactID))
        assertTrue(manager.unblockPeer(contactID, meshService, announces = false))

        assertFalse(manager.isPeerBlocked(contactID))
        assertTrue(state.getMessagesValue().isEmpty())
        assertTrue(state.getPrivateChatsValue().isEmpty())
    }

    @Test
    fun `unblockPeerByNickname resolves offline contact conversation ID symmetrically`() {
        val offlineKey = ByteArray(32) { 0x55 }
        val fingerprint = ContactIdentityResolver.fingerprintHex(offlineKey)
        val contactID = ContactIdentityResolver.contactConversationIdForNoiseKey(offlineKey)

        val meshService = mock<MeshService>()
        whenever(meshService.myPeerID).thenReturn("1111222233334444")
        whenever(meshService.getPeerNicknames()).thenReturn(mapOf(contactID to "offline-peer"))
        whenever(meshService.getPeerInfo(contactID)).thenReturn(null)

        // Block offline contact (no PeerFingerprintManager mapping).
        assertTrue(manager.blockPeerByNickname("offline-peer", meshService) { manager.blockPeer(it, meshService) })
        assertTrue(dataManager.isUserBlocked(fingerprint))

        // Unblock by nickname MUST also resolve fingerprint via resolvePeerFingerprint.
        assertTrue(manager.unblockPeerByNickname("offline-peer", meshService) { manager.unblockPeer(it, meshService) })
        assertFalse(dataManager.isUserBlocked(fingerprint))
    }

    @Test
    fun `isPeerBlocked matches geohash_blocked_users across alias, account DM, contact directory, and 64-hex pubkey`() {
        val app = RuntimeEnvironment.getApplication()
        val favPrefs = app.getSharedPreferences("pcm-favs-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        FavoritesPersistenceService.initializeForTesting(SecureIdentityStateManager(favPrefs, testOnly = true))
        val idPrefs = app.getSharedPreferences("pcm-id-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        ContactDirectory.identityManagerProvider = { SecureIdentityStateManager(idPrefs, testOnly = true) }

        val meshService = mock<MeshService>()
        whenever(meshService.myPeerID).thenReturn("1111222233334444")
        ContactDirectory.initialize(app) { meshService }

        val geoIdentity = NostrIdentity.generate()
        val geoAlias = "nostr_${geoIdentity.publicKeyHex.take(16)}"
        GeohashAliasRegistry.put(geoAlias, geoIdentity.publicKeyHex)

        val accountIdentity = NostrIdentity.generate()
        val accountAlias = "nostr_${accountIdentity.publicKeyHex.take(16)}"
        NostrPeerInteropStore.shared.recordAccountDmAlias(accountAlias, accountIdentity.publicKeyHex)

        val favNoiseKey = ByteArray(32) { 0x66 }
        val favContactID = ContactIdentityResolver.contactConversationIdForNoiseKey(favNoiseKey)
        val favNostrIdentity = NostrIdentity.generate()
        FavoritesPersistenceService.shared.updateFavoriteStatus(favNoiseKey, "favpeer", true)
        FavoritesPersistenceService.shared.updatePeerFavoritedUs(favNoiseKey, true)
        FavoritesPersistenceService.shared.updateNostrPublicKey(favNoiseKey, favNostrIdentity.npub)

        val directIdentity = NostrIdentity.generate()

        assertFalse(manager.isPeerBlocked(geoAlias))
        assertFalse(manager.isPeerBlocked(accountAlias))
        assertFalse(manager.isPeerBlocked(favContactID))
        assertFalse(manager.isPeerBlocked(directIdentity.publicKeyHex))

        dataManager.addGeohashBlockedUser(geoIdentity.publicKeyHex)
        dataManager.addGeohashBlockedUser(accountIdentity.publicKeyHex)
        dataManager.addGeohashBlockedUser(favNostrIdentity.publicKeyHex)
        dataManager.addGeohashBlockedUser(directIdentity.publicKeyHex)

        assertTrue("GeohashAliasRegistry alias must report blocked", manager.isPeerBlocked(geoAlias))
        assertTrue("AccountNostrConversations alias must report blocked", manager.isPeerBlocked(accountAlias))
        assertTrue("ContactDirectory nostrPubkey must report blocked", manager.isPeerBlocked(favContactID))
        assertTrue("Direct 64-hex Nostr pubkey must report blocked", manager.isPeerBlocked(directIdentity.publicKeyHex))
    }

    @Test
    fun `DataManager persists consecutive block and unblock mutations with defensive copies safely under concurrency`() {
        val app = RuntimeEnvironment.getApplication()
        val dm = DataManager(app)
        val fpA = "aa".repeat(32)
        val fpB = "bb".repeat(32)

        dm.addBlockedUser(fpA)
        val prefs = app.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE)
        val storedAfterFirst = prefs.getStringSet("blocked_users", emptySet())!!
        assertEquals(setOf(fpA), storedAfterFirst)

        // Second mutation must produce a fresh persisted set without mutating the previously returned set.
        dm.addBlockedUser(fpB)
        assertEquals("Previous SharedPreferences set must not be mutated in place", setOf(fpA), storedAfterFirst)

        val reloadedAfterAdds = DataManager(app).apply { loadBlockedUsers() }
        assertTrue(reloadedAfterAdds.isUserBlocked(fpA))
        assertTrue(reloadedAfterAdds.isUserBlocked(fpB))

        dm.removeBlockedUser(fpA)
        val reloadedAfterRemove = DataManager(app).apply { loadBlockedUsers() }
        assertFalse(reloadedAfterRemove.isUserBlocked(fpA))
        assertTrue(reloadedAfterRemove.isUserBlocked(fpB))

        // Concurrent writers and readers must never throw ConcurrentModificationException.
        val failure = AtomicReference<Throwable?>(null)
        val startLatch = CountDownLatch(1)
        val writer = Thread {
            try {
                startLatch.await(2, TimeUnit.SECONDS)
                repeat(100) { i ->
                    val fp = "%064x".format(i)
                    dm.addBlockedUser(fp)
                    dm.removeBlockedUser(fp)
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }
        val reader = Thread {
            try {
                startLatch.await(2, TimeUnit.SECONDS)
                repeat(200) {
                    val snapshot = dm.blockedUsers
                    snapshot.forEach { it.length }
                    prefs.getStringSet("blocked_users", emptySet()).orEmpty().forEach { it.length }
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }
        writer.start()
        reader.start()
        startLatch.countDown()
        writer.join(5_000L)
        reader.join(5_000L)
        assertFalse(writer.isAlive)
        assertFalse(reader.isAlive)
        assertEquals("Concurrent block mutations/reads failed: ${failure.get()}", null, failure.get())
    }
}
