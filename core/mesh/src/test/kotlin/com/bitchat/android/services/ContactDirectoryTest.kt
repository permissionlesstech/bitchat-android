package com.bitchat.android.services

import android.content.Context
import android.os.Build
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class ContactDirectoryTest {

    private lateinit var identityManager: SecureIdentityStateManager

    @Before
    fun setup() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences(
            "contact-directory-test-${UUID.randomUUID()}",
            Context.MODE_PRIVATE
        )
        identityManager = SecureIdentityStateManager(prefs, testOnly = true)
        ContactDirectory.initialize(context) { null }
        ContactDirectory.identityManagerProvider = { identityManager }
    }

    @After
    fun tearDown() {
        ContactDirectory.identityManagerProvider = { SecureIdentityStateManager(it) }
    }

    @Test
    fun `an explicit connected peer resolves without scanning the whole mesh`() {
        val peerID = "1111222233334444"
        val mesh = mock<MeshService>()
        whenever(mesh.getPeerInfo(peerID)).thenReturn(PeerInfo(
            id = peerID, nickname = "fixture-name", isConnected = true,
            isDirectConnection = true, noisePublicKey = ByteArray(32) { 1 },
            signingPublicKey = null, isVerifiedNickname = false, lastSeen = 0L,
        ))
        whenever(mesh.getPeerNicknames()).thenReturn(mapOf(peerID to "fixture-name"))
        ContactDirectory.initialize(RuntimeEnvironment.getApplication()) { mesh }

        val resolution = ContactDirectory.resolve(peerID)

        assertEquals(peerID, resolution.meshPeerID)
        assertEquals("fixture-name", resolution.displayName)
        verify(mesh, never()).getPeerNicknames()
    }

    @Test
    fun `offline contact resolves display name from cached fingerprint nickname`() {
        val fingerprint = "ab".repeat(32)
        identityManager.cacheFingerprintNickname(fingerprint, "Alice")

        val resolution = ContactDirectory.resolve("contact_$fingerprint")

        assertEquals("Alice", resolution.displayName)
        assertNull(resolution.meshPeerID)
    }

    @Test
    fun `offline contact without cached nickname has no display name`() {
        val fingerprint = "cd".repeat(32)

        val resolution = ContactDirectory.resolve("contact_$fingerprint")

        assertNull(resolution.displayName)
    }

    @Test
    fun `a claimed Nostr key joins no chats and does not keep its owner from proving it`() = withFavorites { favorites ->
        favorites.updateNostrPublicKey(strangerKey, npub, isProven = false)

        assertEquals(alias, ContactDirectory.canonicalConversationId(alias))
        assertNull(ContactDirectory.resolve(strangerContact).nostrPubkey)

        favorites.updateNostrPublicKey(ownerKey, npub)
        favorites.updateFavoriteStatus(strangerKey, "stranger", isFavorite = true)

        assertNull(favorites.findNostrPubkey(strangerKey))
        assertEquals(
            ContactIdentityResolver.contactConversationIdForNoiseKey(ownerKey),
            ContactDirectory.canonicalConversationId(alias)
        )
    }

    @Test
    fun `a proven Nostr key joins the chats of somebody we have not favorited`() = withFavorites { favorites ->
        favorites.updateNostrPublicKey(strangerKey, npub)

        assertEquals(strangerContact, ContactDirectory.canonicalConversationId(alias))
    }

    @Test
    fun `an update keeps the Nostr keys of favorites and turns the others into claims`() = withFavorites { favorites ->
        val friendNpub = requireNotNull(ContactIdentityResolver.npubFromHex("22".repeat(32)))
        favorites.updateNostrPublicKey(ownerKey, friendNpub)
        favorites.updateFavoriteStatus(ownerKey, "friend", isFavorite = true)
        favorites.updateNostrPublicKey(strangerKey, npub)
        identityManager.storeSecureValue("favorite_peerid_index", "{}")

        FavoritesPersistenceService.initializeForTesting(identityManager)
        val updated = FavoritesPersistenceService.shared
        assertEquals(friendNpub, updated.findNostrPubkey(ownerKey))
        assertNull(updated.findNostrPubkey(strangerKey))
        assertNull(identityManager.getSecureValue("favorite_peerid_index"))

        // The claim is stored, and only the first start after the update takes keys away.
        FavoritesPersistenceService.initializeForTesting(identityManager)
        FavoritesPersistenceService.shared.updateFavoriteStatus(strangerKey, "stranger", isFavorite = true)
        assertEquals(npub, FavoritesPersistenceService.shared.findNostrPubkey(strangerKey))
    }

    @Test
    fun `an update leaves favorites that cannot be read alone`() = withFavorites { _ ->
        identityManager.storeSecureValue("favorite_relationships", "unreadable")
        identityManager.storeSecureValue("favorite_peerid_index", "{}")

        FavoritesPersistenceService.initializeForTesting(identityManager)

        assertEquals("unreadable", identityManager.getSecureValue("favorite_relationships"))
        assertEquals("{}", identityManager.getSecureValue("favorite_peerid_index"))
    }

    private val pubHex = "11".repeat(32)
    private val npub = requireNotNull(ContactIdentityResolver.npubFromHex(pubHex))
    private val alias = "nostr_${pubHex.take(16)}"
    private val strangerKey = ByteArray(32) { 0x55 }
    private val strangerContact = ContactIdentityResolver.contactConversationIdForNoiseKey(strangerKey)
    private val ownerKey = ByteArray(32) { 0x66 }

    private fun withFavorites(test: (FavoritesPersistenceService) -> Unit) {
        FavoritesPersistenceService.initializeForTesting(identityManager)
        ContactDirectory.accountDmPubkeyProvider = { if (it == alias) pubHex else null }
        try {
            test(FavoritesPersistenceService.shared)
        } finally {
            ContactDirectory.accountDmPubkeyProvider = { null }
            FavoritesPersistenceService.resetForTesting()
        }
    }
}
