package com.bitchat.android.invite

import android.content.Context
import android.os.Build
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.groups.AndroidGroupEnvironment
import com.bitchat.android.groups.CrewRadarStore
import com.bitchat.android.groups.GroupCoordinator
import com.bitchat.android.groups.GroupEnvironment
import com.bitchat.android.groups.GroupOutbox
import com.bitchat.android.groups.GroupStatePayload
import com.bitchat.android.groups.GroupStore
import com.bitchat.android.groups.GroupText
import com.bitchat.android.groups.GroupVault
import com.bitchat.android.groups.PendingState
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.AuthenticatedPeerStateCoordinator
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.mesh.SecureAuthenticatedPeerStateStore
import com.bitchat.android.mesh.UnifiedMeshService
import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.noise.AuthenticatedNoiseSession
import com.bitchat.android.nostr.GeohashRepository
import com.bitchat.android.nostr.NostrDirectMessageHandler
import com.bitchat.android.nostr.NostrEmbeddedBitChat
import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.NostrTransport
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.ConversationRepository
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.InMemoryConversationStorageCipher
import com.bitchat.android.services.SeenMessageStore
import com.bitchat.android.ui.ChatState
import com.bitchat.android.ui.EnglishStrings
import com.bitchat.android.ui.MessageManager
import com.bitchat.android.ui.NoiseSessionDelegate
import com.bitchat.android.ui.PrivateChatManager
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * An invite accepted over Nostr names a Noise key, but nothing in it proves that key. A stranger names
 * Bob's, with their own Nostr and Ed25519 keys, before we have ever met Bob.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class NoiseKeyClaimTest {

    /** Synthetic person. The stranger gets Bob's [noiseKey], which Bob's phone announces to everyone. */
    private class Person(val nickname: String, seed: Int, val noiseKey: ByteArray) {
        private val signer = Ed25519PrivateKeyParameters(ByteArray(32) { (it + seed).toByte() }, 0)
        val signingKey: ByteArray = signer.generatePublicKey().encoded
        val nostr: NostrIdentity = NostrIdentity.generate()
        val fingerprint: String = ContactIdentityResolver.fingerprintHex(noiseKey)
        val peerID: String = fingerprint.take(16)

        fun sign(data: ByteArray): ByteArray = Ed25519Signer().run {
            init(true, signer)
            update(data, 0, data.size)
            generateSignature()
        }

        /** iOS before 2.2.4 sends it without the Ed25519 signature. */
        fun acceptance(hasBothSignatures: Boolean): String = requireNotNull(
            FriendInvite.makeSigned(nickname, noiseKey, signingKey, nostr, ::sign)
        ).favoriteAcceptancePayload(includeEd25519Binding = hasBothSignatures)
    }

    private class MemoryVault : GroupVault {
        private var bytes: ByteArray? = null
        override fun load() = bytes?.let { GroupVault.Contents.Data(it) } ?: GroupVault.Contents.Empty
        override fun save(bytes: ByteArray): Boolean {
            this.bytes = bytes
            return true
        }
        override fun wipe(): Boolean {
            bytes = null
            return true
        }
    }

    /** The app's own environment. Only the two transports are replaced, to record what they send. */
    private class RecordingEnvironment(
        app: AndroidGroupEnvironment,
        private val admin: Person
    ) : GroupEnvironment by app {
        val sentOverMesh = mutableListOf<Pair<String, ByteArray>>()
        val sentOverNostr = mutableListOf<Pair<String, ByteArray>>()

        override val nickname get() = admin.nickname
        override fun myNostrIdentity() = admin.nostr
        override val isNostrConnected get() = true

        override fun sendState(payload: ByteArray, kind: PendingState, peerID: String) {
            sentOverMesh += peerID to payload
        }

        override fun sendStateViaNostr(
            payload: ByteArray,
            kind: PendingState,
            pubkeyHex: String,
            conversationID: String?,
            onResult: (Boolean) -> Unit
        ) {
            sentOverNostr += pubkeyHex to payload
            onResult(true)
        }

        override fun appendMessage(conversationID: String, message: BitchatMessage) = true
        override fun text(id: GroupText, vararg arguments: Any) = id.name
        override fun schedule(delayMs: Long, action: () -> Unit) = GroupEnvironment.Cancellable {}
    }

    private val app = RuntimeEnvironment.getApplication()
    private val bobsNoiseKey = ByteArray(32) { (it + 0x31).toByte() }
    private val admin = Person("admin", 0x11, ByteArray(32) { (it + 0x71).toByte() })
    private val bob = Person("bob", 0x41, bobsNoiseKey)
    private val stranger = Person("bob", 0x51, bobsNoiseKey)

    private val mesh = mock<UnifiedMeshService>()
    private lateinit var scope: CoroutineScope
    private lateinit var repository: ConversationRepository
    private lateinit var databaseName: String
    private lateinit var handler: NostrDirectMessageHandler
    private val favorites get() = FavoritesPersistenceService.shared

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        AppStateStore.clear()
        databaseName = "noise-key-claim-${UUID.randomUUID()}.db"
        repository = ConversationRepository(
            context = app,
            dispatcher = Dispatchers.Unconfined,
            databaseName = databaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        AppStateStore.setConversationRepositoryForTest(repository)

        val prefs = app.getSharedPreferences("noise-key-claim-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        FavoritesPersistenceService.initializeForTesting(SecureIdentityStateManager(prefs, testOnly = true))

        whenever(mesh.myPeerID).thenReturn(admin.peerID)
        whenever(mesh.getIdentityFingerprint()).thenReturn(admin.fingerprint)
        whenever(mesh.getStaticNoisePublicKey()).thenReturn(admin.noiseKey)
        whenever(mesh.getSigningPublicKey()).thenReturn(admin.signingKey)
        whenever(mesh.signData(any())).thenAnswer { admin.sign(it.getArgument(0)) }
        whenever(mesh.getPeerNicknames()).thenReturn(emptyMap())
        setMesh(mesh)

        val state = ChatState(scope).apply { setNickname(admin.nickname) }
        val dataManager = DataManager(app)
        val seenStore = mock<SeenMessageStore>()
        whenever(seenStore.hasDelivered(any())).thenReturn(false)
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)
        handler = NostrDirectMessageHandler(
            application = app,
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
            repo = GeohashRepository(app, state, dataManager, scope),
            dataManager = dataManager,
            seenStoreProvider = { seenStore },
            nostrTransportProvider = { mock<NostrTransport>() },
            strings = EnglishStrings
        )
    }

    @After
    fun tearDown() {
        setMesh(null)
        FavoritesPersistenceService.resetForTesting()
        AppStateStore.clear()
        AppStateStore.setConversationRepositoryForTest(null)
        repository.closeForTest()
        app.deleteDatabase(databaseName)
        scope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `a session with Bob ends a stranger's claim, and then his own acceptance counts`() =
        sessionEndsClaim(hasBothSignatures = true)

    @Test
    fun `a session with Bob ends a claim without the second signature too`() =
        sessionEndsClaim(hasBothSignatures = false)

    private fun sessionEndsClaim(hasBothSignatures: Boolean) {
        acceptsOverNostr(stranger, hasBothSignatures)
        // Nobody can tell them apart yet, so the first one stays.
        acceptsOverNostr(bob)
        assertEquals(stranger.nostr.npub, favorites.findNostrPubkey(bobsNoiseKey))

        meetBob()
        assertNull(favorites.getFavoriteStatus(bobsNoiseKey))
        assertNull(favorites.findNostrPubkeyForPeerID(bob.peerID))

        acceptsOverNostr(bob)
        assertEquals(bob.nostr.npub, favorites.findNostrPubkey(bobsNoiseKey))
        assertArrayEquals(bob.signingKey, favorites.getFavoriteStatus(bobsNoiseKey)?.peerSigningPublicKey)
    }

    @Test
    fun `a favorite stays one without the stranger's npub`() {
        acceptsOverNostr(stranger)
        favorites.updateFavoriteStatus(bobsNoiseKey, "bob", isFavorite = true)
        assertTrue(favorites.getFavoriteStatus(bobsNoiseKey)!!.isMutual)

        meetBob()

        val favorite = requireNotNull(favorites.getFavoriteStatus(bobsNoiseKey))
        assertTrue(favorite.isFavorite)
        // Mutual favorites with an npub get private messages over Nostr.
        assertFalse(favorite.isMutual)
        assertNull(favorite.peerNostrPublicKey)
    }

    @Test
    fun `a session keeps an acceptance that is Bob's own`() {
        acceptsOverNostr(bob)
        val accepted = favorites.getFavoriteStatus(bobsNoiseKey)

        meetBob()

        assertEquals(accepted, favorites.getFavoriteStatus(bobsNoiseKey))
        assertEquals(bob.nostr.npub, favorites.findNostrPubkeyForPeerID(bob.peerID))
    }

    @Test
    fun `a session keeps the npub that Bob told us in an earlier one`() {
        favorites.updateNostrPublicKey(bobsNoiseKey, bob.nostr.npub)
        // A repeated message over Nostr says nothing new, so it takes no trust away.
        acceptsOverNostr(bob, hasBothSignatures = false)
        meetBob()
        assertEquals(bob.nostr.npub, favorites.findNostrPubkey(bobsNoiseKey))
    }

    @Test
    fun `Bob's npub from a session does not keep the stranger's signing key`() {
        acceptsOverNostr(stranger)
        favorites.updateNostrPublicKey(bobsNoiseKey, bob.nostr.npub)

        assertNull(favorites.getFavoriteStatus(bobsNoiseKey)?.peerSigningPublicKey)
    }

    @Test
    fun `the group key goes to Bob's npub if both signatures are his`() {
        acceptsOverNostr(bob)

        assertEquals(listOf(bob.nostr.publicKeyHex), nostrKeysThatGetTheGroupKey())
    }

    @Test
    fun `the group key never goes to a stranger who claimed Bob's Noise key`() =
        strangerGetsNoGroupKey(hasBothSignatures = true)

    @Test
    fun `the group key never goes to a claim without the second signature`() =
        strangerGetsNoGroupKey(hasBothSignatures = false)

    /** As with a member we never met, no session has ended the claim here. */
    private fun strangerGetsNoGroupKey(hasBothSignatures: Boolean) {
        acceptsOverNostr(stranger, hasBothSignatures)
        // A plain message from the same npub and a restart must not make it more credible.
        receive(stranger, "[FAVORITED]:${stranger.nostr.npub}")
        FavoritesPersistenceService.initializeForTesting(favorites.identityStateManager)
        assertEquals(stranger.nostr.npub, favorites.findNostrPubkey(bobsNoiseKey))

        assertEquals(emptyList<String>(), nostrKeysThatGetTheGroupKey())
    }

    private fun acceptsOverNostr(person: Person, hasBothSignatures: Boolean = true) =
        receive(person, person.acceptance(hasBothSignatures))

    /** A Noise session proves Bob's Ed25519 key, by the way the app takes. */
    private fun meetBob() {
        val state = AuthenticatedPeerState(PeerCapabilities.GROUPS, bob.signingKey)
        val session = AuthenticatedNoiseSession(bob.noiseKey, ByteArray(32) { 1 })
        val stored = favorites.identityStateManager
        // The app's store opens the AndroidKeyStore, which JVM tests lack.
        Mockito.mockConstruction(SecureIdentityStateManager::class.java) { identities, _ ->
            whenever(identities.storeAuthenticatedPeerState(any(), any(), any())).thenAnswer {
                stored.storeAuthenticatedPeerState(it.getArgument(0), it.getArgument(1), it.getArgument(2))
            }
        }.use {
            var npubWhenReady: String? = "not ready"
            val coordinator = AuthenticatedPeerStateCoordinator(
                scope = scope,
                authenticatedSessionProvider = { session },
                withAuthenticatedSession = { _, _, action -> action() },
                store = SecureAuthenticatedPeerStateStore(app),
                localStateProvider = { AuthenticatedPeerState(PeerCapabilities.GROUPS, admin.signingKey) },
                applyAuthenticatedState = { _, _, _ -> },
                sendState = { _, _, _ -> true },
                onResolution = { npubWhenReady = favorites.findNostrPubkey(bobsNoiseKey) }
            )
            coordinator.onSessionAuthenticated(bob.peerID, bob.noiseKey, session.sessionToken)
            assertTrue(coordinator.receive(bob.peerID, state, session))
            assertEquals(favorites.findNostrPubkey(bobsNoiseKey), npubWhenReady)
        }
    }

    private fun receive(person: Person, content: String) {
        val giftWrap = NostrProtocol.createBitchatPrivateMessage(
            content = requireNotNull(
                NostrEmbeddedBitChat.encodePMForNostr(
                    content = content,
                    messageID = UUID.randomUUID().toString(),
                    recipientPeerID = admin.peerID,
                    senderPeerID = person.peerID
                )
            ),
            recipientPubkey = admin.nostr.publicKeyHex,
            senderIdentity = person.nostr,
            preferredFormat = NostrProtocol.EnvelopeFormat.NIP44_V2
        ).single()
        handler.onGiftWrap(giftWrap, geohash = "", identity = admin.nostr)
    }

    /** The admin makes a group with the real Bob, who is near and gets the key over the mesh too. */
    private fun nostrKeysThatGetTheGroupKey(): List<String> {
        whenever(mesh.getPeerNicknames()).thenReturn(mapOf(bob.peerID to bob.nickname))
        whenever(mesh.hasEstablishedSession(bob.peerID)).thenReturn(true)
        whenever(mesh.getPeerFingerprint(bob.peerID)).thenReturn(bob.fingerprint)
        whenever(mesh.getPeerInfo(bob.peerID)).thenReturn(
            PeerInfo(
                bob.peerID, bob.nickname, true, true, bob.noiseKey, bob.signingKey, true, 0L,
                PeerCapabilities.GROUPS, true
            )
        )
        val proven = AuthenticatedPeerState(PeerCapabilities.GROUPS, bob.signingKey)
        // The group environment opens the identity store with the AndroidKeyStore, which JVM tests lack.
        return Mockito.mockConstruction(SecureIdentityStateManager::class.java) { identities, _ ->
            whenever(identities.getAuthenticatedPeerState(bob.fingerprint)).thenReturn(proven)
        }.use {
            val environment = RecordingEnvironment(AndroidGroupEnvironment(app, mock()), admin)
            val store = newStore()
            val coordinator = GroupCoordinator(
                store, GroupOutbox(MemoryVault()), environment, CrewRadarStore(scope)
            )
            assertTrue(coordinator.load())

            val result = coordinator.createGroup("trip", listOf(bob.fingerprint))
            assertTrue(result.message, result.success)

            assertEquals(listOf(bob.peerID), environment.sentOverMesh.map { it.first })
            val bobsState = requireNotNull(GroupStatePayload.decode(environment.sentOverMesh.single().second))
            val member = requireNotNull(bobsState.group.member(bob.fingerprint))
            assertArrayEquals(bob.signingKey, member.signingKey)

            val recipients = environment.sentOverNostr
                .filter { (_, payload) ->
                    GroupStatePayload.decode(payload)?.key.contentEquals(bobsState.key)
                }
                .map { it.first }
            // The other members send to the npub that the group names.
            assertEquals(recipients.singleOrNull(), member.nostrPubkeyHex)
            recipients
        }
    }

    /** The constructor is internal to the module of the group code. */
    private fun newStore(): GroupStore {
        val now: () -> Long = System::currentTimeMillis
        return GroupStore::class.java
            .getConstructor(GroupVault::class.java, Function0::class.java)
            .newInstance(MemoryVault(), now)
    }

    private fun setMesh(mesh: UnifiedMeshService?) {
        MeshServiceHolder::class.java.getDeclaredField("unifiedMeshService").apply {
            isAccessible = true
            set(MeshServiceHolder, mesh)
        }
    }
}
