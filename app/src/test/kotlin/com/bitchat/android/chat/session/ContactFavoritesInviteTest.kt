package com.bitchat.android.chat.session

import android.content.Context
import android.os.Build
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.chat.NoiseSessionDelegate
import com.bitchat.android.chat.PrivateChatManager
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.invite.FriendInvite
import com.bitchat.android.invite.FriendInviteAcceptResult
import com.bitchat.android.invite.FriendInviteError
import com.bitchat.android.invite.GroupInvite
import com.bitchat.android.invite.GroupInviteTest
import com.bitchat.android.language.EnglishStrings
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.nostr.dm.NostrPeerInteropStore
import com.bitchat.android.nostr.dm.NostrPeerWireMode
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.FavoritesAccess
import com.bitchat.android.services.routing.MessageRouterAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class ContactFavoritesInviteTest {
    private lateinit var scope: CoroutineScope
    private lateinit var identityManager: SecureIdentityStateManager
    private lateinit var peerInteropStore: NostrPeerInteropStore

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("contact-favorites-invite-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        app.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        identityManager = SecureIdentityStateManager(prefs, testOnly = true)
        FavoritesPersistenceService.initializeForTesting(identityManager)
        peerInteropStore = NostrPeerInteropStore()
    }

    @After
    fun tearDown() {
        FavoritesPersistenceService.resetForTesting()
        scope.cancel()
    }

    private fun makeEd25519KeyPair(seedByte: Byte): Pair<Ed25519PrivateKeyParameters, ByteArray> {
        val priv = Ed25519PrivateKeyParameters(ByteArray(32) { (it + seedByte).toByte() }, 0)
        return priv to priv.generatePublicKey().encoded
    }

    private fun signEd25519(priv: Ed25519PrivateKeyParameters, message: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, priv)
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    private fun createSubject(
        myNoiseKey: ByteArray?,
        myEdPriv: Ed25519PrivateKeyParameters?,
        myEdPub: ByteArray?,
        dataManager: DataManager = DataManager(RuntimeEnvironment.getApplication()),
        state: ChatState = ChatState(scope).apply { setNickname("bob") }
    ): ContactFavorites {
        val app = RuntimeEnvironment.getApplication()
        val btMesh = mock<BluetoothMeshService>()
        val unifiedMesh = mock<MeshService>()
        whenever(unifiedMesh.myPeerID).thenReturn("1122334455667788")
        whenever(unifiedMesh.getStaticNoisePublicKey()).thenReturn(myNoiseKey)
        whenever(unifiedMesh.getSigningPublicKey()).thenReturn(myEdPub)
        if (myEdPriv != null) {
            whenever(unifiedMesh.signData(any())).thenAnswer { invocation ->
                signEd25519(myEdPriv, invocation.getArgument(0))
            }
        }
        val privateChatManager = PrivateChatManager(
            state = state,
            messageManager = MessageManager(state),
            dataManager = dataManager,
            noiseSessionDelegate = mock<NoiseSessionDelegate>(),
            routerAccess = MessageRouterAccess(app),
            favoritesAccess = FavoritesAccess(app),
            strings = EnglishStrings
        )
        return ContactFavorites(
            application = app,
            state = state,
            dataManager = dataManager,
            privateChatManager = privateChatManager,
            identityManager = identityManager,
            meshAccess = MeshAccess.forTest(btMesh, unifiedMesh),
            routerAccess = MessageRouterAccess(app),
            favoritesAccess = FavoritesAccess(app)
        )
    }

    @Test
    fun `acceptInvite syncs both favorite stores, caches NIP-44 v2 mode, and sends co-signed acceptance`() = runBlocking<Unit> {
        val myNoise = ByteArray(32) { (it + 0x11).toByte() }
        val (myEdPriv, myEdPub) = makeEd25519KeyPair(0x21)
        val myNostr = NostrIdentity.generate()

        val peerNoise = ByteArray(32) { (it + 0x31).toByte() }
        val (peerEdPriv, peerEdPub) = makeEd25519KeyPair(0x41)
        val peerNostr = NostrIdentity.generate()
        // Pre-seed stale STANDARD_NIP17_PLAINTEXT mode to ensure accepting a BitChat invite upgrades it.
        peerInteropStore.recordMode(NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT, peerNostr.publicKeyHex)

        val peerInvite = requireNotNull(
            FriendInvite.makeSigned(
                nickname = "alice",
                noisePublicKey = peerNoise,
                signingPublicKey = peerEdPub,
                nostrIdentity = peerNostr,
                signWithEd25519 = { signEd25519(peerEdPriv, it) }
            )
        )

        val dataManager = DataManager(RuntimeEnvironment.getApplication())
        val state = ChatState(scope).apply { setNickname("bob") }
        val subject = createSubject(myNoise, myEdPriv, myEdPub, dataManager, state)

        var dispatchedTo: String? = null
        var dispatchedNpub: String? = null
        var dispatchedPayload: String? = null

        val result = subject.acceptInvite(
            rawText = peerInvite.sharePayloadText(),
            favorites = FavoritesPersistenceService.shared,
            peerInteropStore = peerInteropStore,
            nostrIdentityProvider = { myNostr },
            isKnownGroupMember = { false },
            dispatchFavoriteNotification = { toPeerID, recipientNpubHint, customFavoritePayload ->
                dispatchedTo = toPeerID
                dispatchedNpub = recipientNpubHint
                dispatchedPayload = customFavoritePayload
            }
        )

        assertTrue(result is FriendInviteAcceptResult.Accepted)
        val accepted = result as FriendInviteAcceptResult.Accepted
        assertEquals(peerInvite.contactConversationID, accepted.conversationID)

        // Store 1: FavoritesPersistenceService mutual favorite + peerID index
        val rel = requireNotNull(FavoritesPersistenceService.shared.getFavoriteStatus(peerNoise))
        assertTrue(rel.isFavorite)
        assertTrue(rel.theyFavoritedUs)
        assertTrue(rel.isMutual)
        assertEquals(peerInvite.nostrNpub, rel.peerNostrPublicKey)
        assertEquals("alice", rel.peerNickname)
        assertEquals(
            peerInvite.nostrNpub,
            FavoritesPersistenceService.shared.findNostrPubkeyForPeerID(peerInvite.shortPeerID)
        )

        // Store 2: DataManager + reactive ChatState sets
        assertTrue(dataManager.favoritePeers.contains(peerInvite.noiseFingerprint))
        assertTrue(state.favoritePeers.value.contains(peerInvite.noiseFingerprint))
        assertTrue(state.peerFavoritedUs.value.contains(peerInvite.noiseFingerprint))

        // Identity cache + NostrPeerInteropStore upgrade to BITCHAT_NIP44_V2
        assertEquals(
            peerInvite.noiseFingerprint,
            identityManager.getCachedNoiseFingerprint(peerInvite.noiseKeyHex)
        )
        assertEquals(
            NostrPeerWireMode.BITCHAT_NIP44_V2,
            peerInteropStore.mode(peerNostr.publicKeyHex)
        )
        assertEquals(
            peerNostr.publicKeyHex.lowercase(),
            peerInteropStore.accountDmPubkey("nostr_${peerNostr.publicKeyHex.lowercase().take(16)}")
        )

        // Outbound acceptance payload carries our co-signed bundle
        assertEquals(peerInvite.contactConversationID, dispatchedTo)
        assertEquals(peerInvite.nostrNpub, dispatchedNpub)
        val parsedAcceptance = requireNotNull(
            FriendInvite.parseFavoriteAcceptancePayload(
                content = requireNotNull(dispatchedPayload),
                expectedSenderPubkeyHex = myNostr.publicKeyHex,
                nickname = "bob"
            )
        )
        assertTrue(parsedAcceptance.noisePublicKey.contentEquals(myNoise))
        assertTrue(parsedAcceptance.hasVerifiedEd25519Binding)
    }

    @Test
    fun `acceptInvite rejects self, missing identity, blocked mesh or Nostr peer, and invalid links`() = runBlocking<Unit> {
        val myNoise = ByteArray(32) { (it + 0x51).toByte() }
        val (myEdPriv, myEdPub) = makeEd25519KeyPair(0x61)
        val myNostr = NostrIdentity.generate()

        val peerNoise = ByteArray(32) { (it + 0x71).toByte() }
        val (peerEdPriv, peerEdPub) = makeEd25519KeyPair(0x12)
        val peerNostr = NostrIdentity.generate()
        val peerInvite = requireNotNull(
            FriendInvite.makeSigned(
                nickname = "alice",
                noisePublicKey = peerNoise,
                signingPublicKey = peerEdPub,
                nostrIdentity = peerNostr,
                signWithEd25519 = { signEd25519(peerEdPriv, it) }
            )
        )
        val peerUrl = requireNotNull(peerInvite.universalUrl())

        // 1. Invalid link
        val dataManager = DataManager(RuntimeEnvironment.getApplication())
        val subject = createSubject(myNoise, myEdPriv, myEdPub, dataManager)
        assertEquals(
            FriendInviteAcceptResult.Failed(FriendInviteError.INVALID_LINK),
            subject.acceptInvite("https://example.com/not-an-invite", isKnownGroupMember = { false })
        )

        // 2. Missing own identity
        val noIdentitySubject = createSubject(null, null, null, dataManager)
        assertEquals(
            FriendInviteAcceptResult.Failed(FriendInviteError.MISSING_OWN_IDENTITY),
            noIdentitySubject.acceptInvite(peerUrl, isKnownGroupMember = { false })
        )

        // 3. Self invite
        val selfInvite = requireNotNull(
            subject.buildMyFriendInvite(nostrIdentityProvider = { myNostr })
        )
        assertEquals(
            FriendInviteAcceptResult.Failed(FriendInviteError.CANNOT_INVITE_SELF),
            subject.acceptInvite(requireNotNull(selfInvite.universalUrl()), isKnownGroupMember = { false })
        )

        // 4. Mesh-blocked contact
        dataManager.addBlockedUser(peerInvite.noiseFingerprint)
        assertEquals(
            FriendInviteAcceptResult.Failed(FriendInviteError.BLOCKED_CONTACT),
            subject.acceptInvite(peerUrl, isKnownGroupMember = { false })
        )
        assertNull(FavoritesPersistenceService.shared.getFavoriteStatus(peerNoise))
        dataManager.removeBlockedUser(peerInvite.noiseFingerprint)

        // 5. Geohash/Nostr-blocked contact
        dataManager.addGeohashBlockedUser(peerNostr.publicKeyHex.lowercase())
        assertEquals(
            FriendInviteAcceptResult.Failed(FriendInviteError.BLOCKED_CONTACT),
            subject.acceptInvite(peerUrl, isKnownGroupMember = { false })
        )
        assertNull(FavoritesPersistenceService.shared.getFavoriteStatus(peerNoise))
    }

    @Test
    fun `accepting a group invite favorites the inviter, who has yet to decide, and tells them who we are`() = runBlocking<Unit> {
        val (myEdPriv, myEdPub) = makeEd25519KeyPair(0x61)
        val myNostr = NostrIdentity.generate()
        val invite = requireNotNull(GroupInvite.parse(groupLink))
        val subject = createSubject(ByteArray(32) { (it + 0x51).toByte() }, myEdPriv, myEdPub)
        var payload: String? = null

        val result = subject.acceptInvite(
            rawText = groupLink,
            peerInteropStore = peerInteropStore,
            nostrIdentityProvider = { myNostr },
            isKnownGroupMember = { false },
            isInGroup = { false },
            dispatchFavoriteNotification = { _, _, sent -> payload = sent }
        )

        assertEquals(
            invite.contactConversationID,
            (result as FriendInviteAcceptResult.Accepted).conversationID
        )
        val inviter = requireNotNull(FavoritesPersistenceService.shared.getFavoriteStatus(invite.noisePublicKey))
        assertTrue(inviter.isFavorite)
        assertFalse(inviter.theyFavoritedUs)
        assertArrayEquals(invite.signingPublicKey, inviter.peerSigningPublicKey)
        val acceptance = requireNotNull(
            FriendInvite.parseFavoriteAcceptancePayload(requireNotNull(payload), myNostr.publicKeyHex, "")
        )
        assertEquals("bob", acceptance.nickname)
        assertTrue(acceptance.hasVerifiedEd25519Binding)
    }

    @Test
    fun `an invite to a group we are in, or from someone known with another key, changes nothing`() = runBlocking<Unit> {
        val (myEdPriv, myEdPub) = makeEd25519KeyPair(0x61)
        val invite = requireNotNull(GroupInvite.parse(groupLink))
        val subject = createSubject(ByteArray(32) { (it + 0x51).toByte() }, myEdPriv, myEdPub)
        suspend fun accept(isInGroup: Boolean) = subject.acceptInvite(
            rawText = groupLink,
            peerInteropStore = peerInteropStore,
            nostrIdentityProvider = { NostrIdentity.generate() },
            isKnownGroupMember = { false },
            isInGroup = { it == invite.groupConversationID && isInGroup },
            dispatchFavoriteNotification = { _, _, _ -> fail("nobody is told") }
        )

        assertEquals(FriendInviteAcceptResult.Failed(FriendInviteError.ALREADY_IN_GROUP), accept(isInGroup = true))
        assertNull(FavoritesPersistenceService.shared.getFavoriteStatus(invite.noisePublicKey))

        FavoritesPersistenceService.shared.updateNostrPublicKey(
            invite.noisePublicKey, NostrIdentity.generate().npub
        )
        assertEquals(
            FriendInviteAcceptResult.Failed(FriendInviteError.KNOWN_WITH_OTHER_KEYS),
            accept(isInGroup = false)
        )
        assertFalse(FavoritesPersistenceService.shared.getFavoriteStatus(invite.noisePublicKey)?.isFavorite == true)
    }

    private val groupLink = "https://bitchat.free/crew#${GroupInviteTest.TRIP}"
}
