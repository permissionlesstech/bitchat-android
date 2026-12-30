package com.bitchat.android.services

import android.content.Context
import android.os.Build
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.nostr.GeohashConversationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        ContactDirectory.accountDmPubkeyProvider = { null }
        GeohashConversationRegistry.resetForTesting()
        FavoritesPersistenceService.resetForTesting()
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
    fun `geohash DM conversations never canonicalize or alias into a saved contact`() {
        val noiseKey = ByteArray(32) { (0x30 + it).toByte() }
        val pubkeyHex = "ab12cd34".repeat(8)
        val npub = requireNotNull(ContactIdentityResolver.npubFromHex(pubkeyHex))
        val contactID = ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey)
        val geoDmID = requireNotNull(ContactIdentityResolver.geohashDmConversationId("U4PRUY", pubkeyHex))
        val legacyAlias = "nostr_${pubkeyHex.take(16)}"

        FavoritesPersistenceService.resetForTesting()
        FavoritesPersistenceService.initializeForTesting(identityManager)
        FavoritesPersistenceService.shared.updateFavoriteStatus(noiseKey, "SavedFriend", true)
        FavoritesPersistenceService.shared.updateNostrPublicKey(noiseKey, npub)

        // New nostr_geo_<gh>_<64hex> stays isolated, lowercase-normalized, and redacted in logs.
        assertEquals("nostr_geo_u4pruy_$pubkeyHex", geoDmID)
        assertEquals(geoDmID, ContactDirectory.canonicalConversationId("  NOSTR_GEO_U4PRUY_${pubkeyHex.uppercase()}  "))
        assertEquals("nostr_geo_<redacted>", ContactIdentityResolver.redactForLog("  NOSTR_GEO_U4PRUY_${pubkeyHex.uppercase()}  "))
        assertEquals("nostr_<redacted>", ContactIdentityResolver.redactForLog("  NOSTR_${pubkeyHex.uppercase()}  "))
        assertEquals(legacyAlias, ContactIdentityResolver.redactForLog(legacyAlias))
        assertEquals(contactID, ContactIdentityResolver.redactForLog(contactID))
        assertNull(ContactIdentityResolver.redactForLog(null))
        assertNull(ContactIdentityResolver.geohashDmConversationId("invalid_a", pubkeyHex))

        // Unambiguous legacy nostr_<16hex> geohash conversation canonicalizes to nostr_geo_...
        // regardless of hex/prefix case and never merges into contact_<fp>.
        GeohashConversationRegistry.set(legacyAlias, "u4pruy", pubkeyHex)
        assertEquals(geoDmID, ContactDirectory.canonicalConversationId(legacyAlias))
        assertEquals(geoDmID, ContactDirectory.canonicalConversationId("NOSTR_${pubkeyHex.take(16).uppercase()}"))
        assertEquals(geoDmID, ContactDirectory.canonicalConversationId("nostr_${pubkeyHex.take(16).uppercase()}"))
        val contactAliases = ContactDirectory.aliasesForConversation(contactID)
        assertFalse(legacyAlias in contactAliases)
        assertEquals(true, "nostr_$pubkeyHex" in contactAliases)

        // When no legacy geohash claims shortAlias, only an exact owner receives it in aliasesForConversation
        // (prevents 16-hex prefix collisions from merging BLE favorites and non-favorite account DMs).
        GeohashConversationRegistry.resetForTesting()
        ContactDirectory.accountDmPubkeyProvider = { if (it == legacyAlias) pubkeyHex.take(16) + "ff".repeat(24) else null }
        assertFalse(legacyAlias in ContactDirectory.aliasesForConversation(contactID))
        ContactDirectory.accountDmPubkeyProvider = { null }
        assertFalse(legacyAlias in ContactDirectory.aliasesForConversation(contactID))
        assertEquals(legacyAlias, ContactDirectory.canonicalConversationId(legacyAlias))
        ContactDirectory.accountDmPubkeyProvider = { if (it == legacyAlias) pubkeyHex else null }
        assertEquals(true, legacyAlias in ContactDirectory.aliasesForConversation(contactID))
    }
}
