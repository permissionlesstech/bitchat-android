package com.bitchat.android.ui

import android.app.Application
import android.content.Context
import android.os.Build
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.features.media.remote.RemoteMediaService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.nostr.NostrBackgroundRuntime
import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.services.SeenMessageStore
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Blocking from a person's profile. All people, keys and places are synthetic. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE, application = EnglishApplication::class)
@OptIn(ExperimentalCoroutinesApi::class)
class BlockConversationTest {
    private val geohash = "s00000"
    private val application: Application = RuntimeEnvironment.getApplication()
    private val constructionStubs = mutableListOf<MockedConstruction<*>>()
    private lateinit var scope: CoroutineScope
    private lateinit var viewModel: ChatViewModel
    private lateinit var mesh: MeshService

    @Before
    fun setUp() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        scope = CoroutineScope(SupervisorJob() + dispatcher)
        AppStateStore.clear()
        MeshServiceHolder.clear()
        MessageRouter.disableSchedulerForTesting = true
        MessageRouter.resetForTesting()

        FavoritesPersistenceService.initializeForTesting(identityStore("favorites"))
        val contacts = identityStore("contacts")
        ContactDirectory.identityManagerProvider = { contacts }
        mesh = mock()
        whenever(mesh.myPeerID).thenReturn("1111222233334444")
        whenever(mesh.getPeerNicknames()).thenReturn(emptyMap())
        ContactDirectory.initialize(application) { mesh }

        constructionStubs += Mockito.mockConstruction(SecureIdentityStateManager::class.java)
        constructionStubs += Mockito.mockConstruction(NotificationManager::class.java)
        SeenMessageStore.getInstance(application)
        viewModel = ChatViewModel.createForTest(
            application = application,
            bluetoothMeshService = mock<BluetoothMeshService>(),
            unifiedMeshService = mesh,
            scope = scope
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        constructionStubs.forEach { it.close() }
        MessageRouter.resetForTesting()
        MessageRouter.disableSchedulerForTesting = false
        ContactDirectory.identityManagerProvider = { SecureIdentityStateManager(it) }
        FavoritesPersistenceService.resetForTesting()
        GeohashConversationRegistry.clear()
        NostrBackgroundRuntime.participants.clear()
        MeshServiceHolder.clear()
        DataManager(application).clearAllData()
        AppStateStore.clear()
        Dispatchers.resetMain()
    }

    private fun identityStore(name: String) = SecureIdentityStateManager(
        application.getSharedPreferences("$name-${UUID.randomUUID()}", Context.MODE_PRIVATE),
        testOnly = true
    )

    private fun postedBy(pubkey: String) = BitchatMessage(
        id = "post-$pubkey", sender = "fixture-sender", content = "synthetic",
        timestamp = Date(0), senderNostrPubkey = pubkey
    )

    @Test
    fun `someone known over mesh and Nostr is blocked on both`() {
        val noiseKey = ByteArray(32) { 0x47 }
        val nostr = NostrIdentity.generate()
        val contactID = ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey)
        FavoritesPersistenceService.shared.updateFavoriteStatus(noiseKey, "fixture-friend", true)
        FavoritesPersistenceService.shared.updateNostrPublicKey(noiseKey, nostr.npub)

        assertTrue(viewModel.canFavorite(contactID))
        assertTrue(viewModel.canBlock(contactID))
        assertTrue(viewModel.blockConversation(contactID))

        val stored = DataManager(application).apply { loadBlockedUsers(); loadGeohashBlockedUsers() }
        assertTrue(stored.isUserBlocked(ContactIdentityResolver.fingerprintHex(noiseKey)))
        assertTrue(stored.isGeohashUserBlocked(nostr.publicKeyHex))

        viewModel.unblockConversation(contactID)

        assertFalse(viewModel.isGeohashPubkeyBlocked(nostr.publicKeyHex))
        assertFalse(viewModel.privateChatManager.isPeerBlocked(contactID))
    }

    @Test
    fun `the commands cover the same identities as the profile`() {
        val noiseKey = ByteArray(32) { 0x47 }
        val nostr = NostrIdentity.generate()
        val contactID = ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey)
        FavoritesPersistenceService.shared.updateFavoriteStatus(noiseKey, "fixture-friend", true)
        FavoritesPersistenceService.shared.updateNostrPublicKey(noiseKey, nostr.npub)

        whenever(mesh.getPeerNicknames()).thenReturn(mapOf(contactID to "fixture-friend"))

        viewModel.sendMessage("/block fixture-friend")
        assertTrue(viewModel.isGeohashPubkeyBlocked(nostr.publicKeyHex))
        assertTrue(
            DataManager(application).apply { loadBlockedUsers() }
                .isUserBlocked(ContactIdentityResolver.fingerprintHex(noiseKey))
        )

        viewModel.sendMessage("/unblock fixture-friend")
        assertFalse(viewModel.isGeohashPubkeyBlocked(nostr.publicKeyHex))
        assertFalse(viewModel.privateChatManager.isPeerBlocked(contactID))
        assertEquals("unblocked fixture-friend", viewModel.messages.value.last().content)

        // Blocked in a location channel only, so there is no mesh block to find.
        viewModel.blockPlaceFeedAuthor(nostr.publicKeyHex)
        viewModel.sendMessage("/unblock fixture-friend")
        assertFalse(viewModel.isGeohashPubkeyBlocked(nostr.publicKeyHex))
    }

    @Test
    fun `someone from a location channel leaves it without a notice and returns when unblocked`() {
        val pubkey = NostrIdentity.generate().publicKeyHex
        val conversationID = "nostr_${pubkey.take(16)}"
        GeohashConversationRegistry.set(conversationID, "zzzzzz", pubkey)
        NostrBackgroundRuntime.participants.updateParticipant(geohash, pubkey, System.currentTimeMillis())
        AppStateStore.addChannelMessage("geo:$geohash", postedBy(pubkey))

        // There is no mesh identity that a favorite could be stored under.
        assertFalse(viewModel.canFavorite(conversationID))
        assertTrue(viewModel.canBlock(conversationID))
        assertTrue(viewModel.blockConversation(conversationID))

        assertTrue(viewModel.isGeohashPubkeyBlocked(pubkey))
        assertEquals(0, viewModel.geohashParticipantCounts.value[geohash])
        assertTrue(AppStateStore.channelMessages.value["geo:$geohash"].orEmpty().isEmpty())
        assertTrue(viewModel.messages.value.isEmpty())

        viewModel.unblockConversation(conversationID)

        assertFalse(viewModel.isGeohashPubkeyBlocked(pubkey))
        assertEquals(1, viewModel.geohashParticipantCounts.value[geohash])
    }

    @Test
    fun `nothing is offered for someone we cannot identify`() {
        val stranger = "nostr_0123456789abcdef"

        assertFalse(viewModel.canFavorite(stranger))
        assertFalse(viewModel.canBlock(stranger))
        assertFalse(viewModel.blockConversation(stranger))
    }

    @Test
    fun `someone who left the mesh is still blocked from their message`() {
        val noiseKey = ByteArray(32) { 0x47 }
        val peerID = ContactIdentityResolver.fingerprintHex(noiseKey).take(16)
        // The view model has set up its own. This mesh lists nobody, and we never had a session.
        ContactDirectory.initialize(application) { mesh }
        whenever(mesh.getHistoricalPeerInfo(peerID)).thenReturn(
            PeerInfo(
                id = peerID, nickname = "fixture-friend", isConnected = false, isDirectConnection = false,
                noisePublicKey = noiseKey, signingPublicKey = null, isVerifiedNickname = true, lastSeen = 0L
            )
        )
        val message = BitchatMessage(
            sender = "fixture-friend", content = "synthetic", timestamp = Date(0), senderPeerID = peerID
        )
        val actions = MessageUserActions(viewModel, message)

        assertTrue(actions.canBlock)
        actions.block()

        assertTrue(
            DataManager(application).apply { loadBlockedUsers() }
                .isUserBlocked(ContactIdentityResolver.fingerprintHex(noiseKey))
        )
        assertEquals("blocked fixture-friend", viewModel.messages.value.last().content)
    }

    @Test
    fun `a block that finds no identity does not claim to have worked`() {
        viewModel.blockMeshUser("fixture-stranger", "nostr_0123456789abcdef")

        assertTrue(viewModel.messages.value.isEmpty())
    }

    @Test
    fun `blocking by fingerprint or place feed pubkey persists block and passes resolved scopes to media cancellation`() {
        val noiseKey = ByteArray(32) { 0x47 }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val contactID = ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey)
        val nostr = NostrIdentity.generate()
        FavoritesPersistenceService.shared.updateFavoriteStatus(noiseKey, "fixture-friend", true)
        FavoritesPersistenceService.shared.updateNostrPublicKey(noiseKey, nostr.npub)
        MessageRouter.resetForTesting()
        MessageRouter.nostrTransportFactory = { mock() }
        MessageRouter.getInstance(application, mesh)

        val calls = mutableListOf<Pair<Boolean, Set<String>>>()
        val media = mock<RemoteMediaService> {
            on { cancelUploadsForPeerScopes(any()) } doAnswer { inv ->
                val scopes = inv.getArgument<Set<String>>(0)
                val dataManager = DataManager(application).apply {
                    loadBlockedUsers()
                    loadGeohashBlockedUsers()
                }
                val persisted = if (calls.isEmpty()) {
                    dataManager.isUserBlocked(fingerprint)
                } else {
                    dataManager.isGeohashUserBlocked(nostr.publicKeyHex)
                }
                calls += persisted to scopes
                Unit
            }
        }

        val original = RemoteMediaService.instance
        RemoteMediaService.instance = media
        try {
            assertTrue(viewModel.privateChatManager.blockPeer(contactID, mesh, announces = false))
            viewModel.blockPlaceFeedAuthor(nostr.publicKeyHex)
        } finally {
            RemoteMediaService.instance = original
        }
        assertEquals(2, calls.size)
        assertTrue(calls[0].first)
        assertTrue(contactID in calls[0].second && fingerprint.take(16) in calls[0].second)
        assertTrue(calls[1].first)
        assertTrue(nostr.publicKeyHex in calls[1].second && contactID in calls[1].second)
    }
}
