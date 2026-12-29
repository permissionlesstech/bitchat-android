package com.bitchat.android.favorites

import android.content.Context
import android.os.Build
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.services.ContactIdentityResolver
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class NostrKeyOwnerTest {

    private val alice = ByteArray(32) { 0x0A }
    private val bob = ByteArray(32) { 0x0B }
    private val npub = requireNotNull(ContactIdentityResolver.npubFromHex("22".repeat(32)))
    private val otherNpub = requireNotNull(ContactIdentityResolver.npubFromHex("33".repeat(32)))
    private lateinit var storage: SecureIdentityStateManager
    private val favorites get() = FavoritesPersistenceService.shared

    @Before
    fun setup() {
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("nostr-key-owner-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        storage = SecureIdentityStateManager(prefs, testOnly = true)
        restart()
    }

    @After
    fun tearDown() = FavoritesPersistenceService.resetForTesting()

    private fun restart() = FavoritesPersistenceService.initializeForTesting(storage)

    private fun assertOwner(expected: ByteArray?) {
        assertEquals(expected?.toList(), favorites.findNoiseKey(npub)?.toList())
        assertEquals(expected?.let(ContactIdentityResolver::peerIdForNoiseKey), favorites.findPeerIDForNostrPubkey(npub))
    }

    @Test
    fun `an npub that somebody only named is theirs while they are our favorite`() {
        favorites.updateNostrPublicKey(alice, npub)
        assertOwner(null)
        assertNull(favorites.findTrustedNostrPubkey(alice))
        assertEquals(npub, favorites.findNostrPubkey(alice))

        favorites.updateFavoriteStatus(alice, "alice", true)
        assertOwner(alice)
        assertEquals(npub, favorites.findTrustedNostrPubkey(alice))
        assertNull(favorites.findProvenNoiseKey(npub))

        favorites.updateFavoriteStatus(alice, "alice", false)
        assertOwner(null)
    }

    @Test
    fun `a proven npub needs no favorite and stays proven when it is named again or after a restart`() {
        favorites.updateNostrPublicKey(alice, npub, isProven = true)
        favorites.updateNostrPublicKey(alice, npub)
        restart()

        assertOwner(alice)
        assertEquals(alice.toList(), favorites.findProvenNoiseKey(npub)?.toList())
    }

    @Test
    fun `the proof of one npub does not count for another`() {
        favorites.updateNostrPublicKey(alice, otherNpub, isProven = true)
        favorites.updateNostrPublicKey(alice, npub)

        assertOwner(null)
    }

    @Test
    fun `a proof takes the npub from everyone who only named it`() {
        val alicePeerID = ContactIdentityResolver.peerIdForNoiseKey(alice)
        favorites.updateFavoriteStatus(alice, "alice", true)
        favorites.updateNostrPublicKey(alice, npub)
        favorites.updateNostrPublicKeyForPeerID(alicePeerID, npub)
        val changed = mutableListOf<String>()
        favorites.addListener(object : FavoritesChangeListener {
            override fun onFavoriteChanged(noiseKeyHex: String) { changed += noiseKeyHex }
            override fun onAllCleared() = Unit
        })

        favorites.updateNostrPublicKey(bob, npub, isProven = true)
        assertEquals(setOf(alice, bob).map(ContactIdentityResolver::noiseKeyHex).toSet(), changed.toSet())
        restart()

        assertOwner(bob)
        assertNull(favorites.findNostrPubkey(alice))
        assertNull(favorites.findNostrPubkeyForPeerID(alicePeerID))
        assertEquals(alice.toList(), favorites.getFavoriteStatus(alicePeerID)?.peerNoisePublicKey?.toList())
    }

    @Test
    fun `what older versions stored counts as named, not as proven`() {
        val key = ContactIdentityResolver.noiseKeyHex(alice)
        storage.storeSecureValue(
            "favorite_relationships",
            """{"$key":{"peerNoisePublicKeyHex":"$key","peerNostrPublicKey":"$npub","peerNickname":"alice",
                "isFavorite":true,"theyFavoritedUs":true,"favoritedAt":1,"lastUpdated":2}}"""
        )
        restart()

        assertOwner(alice)
        assertNull(favorites.findProvenNoiseKey(npub))
    }
}
