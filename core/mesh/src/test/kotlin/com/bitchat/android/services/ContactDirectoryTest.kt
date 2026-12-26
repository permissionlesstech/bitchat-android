package com.bitchat.android.services

import android.content.Context
import android.os.Build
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
    fun `an entry in the retired peer ID index routes nobody and is deleted`() {
        val attackerPeerID = "1122334455667788"
        val npub = requireNotNull(ContactIdentityResolver.npubFromHex(
            "f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9"
        ))
        identityManager.storeSecureValue("favorite_peerid_index", """{"$attackerPeerID":"$npub"}""")

        com.bitchat.android.favorites.FavoritesPersistenceService.initializeForTesting(identityManager)
        try {
            val favorites = com.bitchat.android.favorites.FavoritesPersistenceService.shared
            assertNull(favorites.findNostrPubkeyForPeerID(attackerPeerID))
            assertNull(favorites.findPeerIDForNostrPubkey(npub))
            assertNull(identityManager.getSecureValue("favorite_peerid_index"))
        } finally {
            com.bitchat.android.favorites.FavoritesPersistenceService.resetForTesting()
        }
    }

    @Test
    fun `non-favorite Nostr relationship does not canonicalize alias or steal favorited npub`() {
        com.bitchat.android.favorites.FavoritesPersistenceService.initializeForTesting(identityManager)
        val pubHex = "f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9"
        val npub = requireNotNull(ContactIdentityResolver.npubFromHex(pubHex))
        val alias = "nostr_${pubHex.take(16)}"
        val strangerKey = ByteArray(32) { 0x55 }
        val friendKey = ByteArray(32) { 0x66 }
        val strangerPeerID = ContactIdentityResolver.peerIdForNoiseKey(strangerKey)
        ContactDirectory.accountDmPubkeyProvider = { if (it == alias) pubHex else null }

        try {
            // Unfavorited relationship (isFavorite = false) must not hijack canonicalConversationId or findFavoriteNoiseKey.
            com.bitchat.android.favorites.FavoritesPersistenceService.shared.updatePeerFavoritedUs(strangerKey, true)
            org.junit.Assert.assertTrue(
                com.bitchat.android.favorites.FavoritesPersistenceService.shared.updateNostrPublicKey(strangerKey, npub)
            )
            assertEquals(alias, ContactDirectory.canonicalConversationId(alias))
            assertNull(com.bitchat.android.favorites.FavoritesPersistenceService.shared.findFavoriteNoiseKey(pubHex))

            // 1:1 uniqueness blocks a second Noise key from binding the same npub.
            org.junit.Assert.assertFalse(
                com.bitchat.android.favorites.FavoritesPersistenceService.shared.updateNostrPublicKey(friendKey, npub)
            )

            // Once favorited by us (isFavorite = true), canonicalConversationId and findFavoriteNoiseKey resolve it.
            com.bitchat.android.favorites.FavoritesPersistenceService.shared.updateFavoriteStatus(strangerKey, "Friend", true)
            assertEquals(
                ContactIdentityResolver.contactConversationIdForNoiseKey(strangerKey),
                ContactDirectory.canonicalConversationId(alias)
            )
            org.junit.Assert.assertTrue(
                com.bitchat.android.favorites.FavoritesPersistenceService.shared
                    .findFavoriteNoiseKey(pubHex)?.contentEquals(strangerKey) == true
            )
            // Unrelated peerID must never inherit another peer's FavoriteRelationship.
            assertNull(
                com.bitchat.android.favorites.FavoritesPersistenceService.shared
                    .getFavoriteStatus(ContactIdentityResolver.peerIdForNoiseKey(friendKey))
            )
            assertEquals(
                true,
                com.bitchat.android.favorites.FavoritesPersistenceService.shared
                    .getFavoriteStatus(strangerPeerID)?.isFavorite
            )
        } finally {
            ContactDirectory.accountDmPubkeyProvider = { null }
            com.bitchat.android.favorites.FavoritesPersistenceService.resetForTesting()
        }
    }
}
