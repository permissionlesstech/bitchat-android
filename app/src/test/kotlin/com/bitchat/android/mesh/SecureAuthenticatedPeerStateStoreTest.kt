package com.bitchat.android.mesh

import android.content.Context
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.PeerCapabilities
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.UUID

/**
 * Pins the persisted lookups the message path relies on for senders the live
 * registry has forgotten: the store must resolve a peer ID to its persisted
 * fingerprint, and a fingerprint to its persisted nickname, through the same
 * records the app already keeps.
 */
@RunWith(RobolectricTestRunner::class)
class SecureAuthenticatedPeerStateStoreTest {

    private val fingerprint = "ab".repeat(32)
    private val peerID = fingerprint.take(16)
    private val signingKey = ByteArray(32) { 0x5A }

    private fun freshStore(): Pair<SecureAuthenticatedPeerStateStore, SecureIdentityStateManager> {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("store-test-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val identity = SecureIdentityStateManager(prefs, testOnly = true)
        return SecureAuthenticatedPeerStateStore(context, identity) to identity
    }

    @Test
    fun `a departed peer resolves by peer ID to its persisted state and nickname`() {
        val (store, identity) = freshStore()
        identity.cacheFingerprintNickname(fingerprint, "relay-a")
        identity.storeAuthenticatedPeerState(fingerprint, AuthenticatedPeerState(PeerCapabilities.NONE, signingKey))

        assertEquals(fingerprint, store.persistedFingerprintFor(peerID))
        assertEquals("relay-a", store.persistedNickname(fingerprint))
        assertArrayEquals(signingKey, store.load(fingerprint)?.signingPublicKey)
    }

    @Test
    fun `a peer this device never persisted resolves to nothing`() {
        val (store, identity) = freshStore()
        identity.cacheFingerprintNickname(fingerprint, "relay-a")

        assertNull("a cached nickname is not a persisted identity", store.persistedFingerprintFor(peerID))
        assertNull(store.load(fingerprint))
    }

    @Test
    fun `a record whose fingerprint field is not 64 hex is ignored`() {
        val (_, identity) = freshStore()
        // The raw string starts with the peer ID but the fingerprint field is only 16 characters.
        // Examined first, it must be skipped and the real record still found.
        val malformed = "$peerID:0:${"00".repeat(32)}"
        val real = "$fingerprint:0:${"5a".repeat(32)}"

        assertEquals(fingerprint, identity.fingerprintFieldFor(peerID, listOf(malformed, real)))
    }

    @Test
    fun `a store instance created before a panic wipe stops resolving persisted fingerprints`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("store-test-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val preWipeIdentity = SecureIdentityStateManager(prefs, testOnly = true)
        val preWipeStore = SecureAuthenticatedPeerStateStore(context, preWipeIdentity)
        val wipeIdentity = SecureIdentityStateManager(prefs, testOnly = true)
        preWipeIdentity.storeAuthenticatedPeerState(fingerprint, AuthenticatedPeerState(PeerCapabilities.NONE, signingKey))
        assertEquals(fingerprint, preWipeStore.persistedFingerprintFor(peerID))

        wipeIdentity.clearIdentityData()
        wipeIdentity.storeAuthenticatedPeerState(fingerprint, AuthenticatedPeerState(PeerCapabilities.NONE, signingKey))

        assertNull(preWipeStore.persistedFingerprintFor(peerID))
        assertEquals(fingerprint, SecureAuthenticatedPeerStateStore(context, wipeIdentity).persistedFingerprintFor(peerID))
    }

    @Test
    fun `corrupt-tail and delimiterless records do not shadow a valid persisted record`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("store-test-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val identity = SecureIdentityStateManager(prefs, testOnly = true)
        val noColon = fingerprint
        val corruptTail = "$fingerprint:not-hex:short"
        val real = "$fingerprint:0:${"5a".repeat(32)}"

        assertEquals(fingerprint, identity.fingerprintFieldFor(peerID, listOf(noColon, corruptTail, real)))

        prefs.edit().putStringSet("authenticated_peer_states_v1", linkedSetOf(noColon, corruptTail, real)).commit()
        assertEquals(fingerprint, identity.findAuthenticatedFingerprintByPeerID(peerID))
        assertArrayEquals(signingKey, identity.getAuthenticatedPeerState(fingerprint)?.signingPublicKey)
    }

    @Test
    fun `uppercase peer IDs resolve while malformed peer IDs return null`() {
        val (store, identity) = freshStore()
        identity.storeAuthenticatedPeerState(fingerprint, AuthenticatedPeerState(PeerCapabilities.NONE, signingKey))

        assertEquals(fingerprint, store.persistedFingerprintFor(peerID.uppercase()))
        assertNull(store.persistedFingerprintFor(peerID.dropLast(1)))
        assertNull(store.persistedFingerprintFor("zzzzzzzzzzzzzzzz"))
    }
}
