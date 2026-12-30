package com.bitchat.android.identity

import android.content.Context
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.PeerCapabilities
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class PrivateMediaCapabilityPinPersistenceTest {
    private val fingerprint = "ab".repeat(32)
    private lateinit var manager: SecureIdentityStateManager
    private lateinit var prefs: android.content.SharedPreferences

    @Before
    fun setup() {
        SecureIdentityStateManager.dropSharedStorage()
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences(
            "private-media-pin-${UUID.randomUUID()}",
            Context.MODE_PRIVATE
        )
        manager = SecureIdentityStateManager(prefs, testOnly = true)
        manager.clearIdentityData()
    }

    @After
    fun tearDown() {
        manager.clearIdentityData()
        SecureIdentityStateManager.dropSharedStorage()
    }

    @Test
    fun `authenticated Ed key and capabilities persist rotate and clear atomically`() {
        val firstKey = ByteArray(32) { 0x11 }
        val rotatedKey = ByteArray(32) { 0x22 }
        assertTrue(manager.storeAuthenticatedPeerState(
            fingerprint,
            AuthenticatedPeerState(PeerCapabilities.PRIVATE_MEDIA, firstKey)
        ))

        val reloaded = SecureIdentityStateManager(prefs, testOnly = true)
        assertArrayEquals(firstKey, reloaded.getAuthenticatedSigningKey(fingerprint))
        assertEquals(
            PeerCapabilities.PRIVATE_MEDIA,
            reloaded.getAuthenticatedPeerState(fingerprint)?.capabilities
        )
        assertTrue(reloaded.isPrivateMediaCapable(fingerprint))

        assertTrue(reloaded.storeAuthenticatedPeerState(
            fingerprint,
            AuthenticatedPeerState(PeerCapabilities.NONE, rotatedKey)
        ))
        assertArrayEquals(rotatedKey, reloaded.getAuthenticatedSigningKey(fingerprint))
        // HSTS-style private-media history is not erased by a no-bit proof.
        assertTrue(reloaded.isPrivateMediaCapable(fingerprint))

        reloaded.clearIdentityData()
        assertFalse(manager.storeAuthenticatedPeerState(
            fingerprint,
            AuthenticatedPeerState(PeerCapabilities.PRIVATE_MEDIA, firstKey)
        ))
        val afterPanic = SecureIdentityStateManager(prefs, testOnly = true)
        assertEquals(null, afterPanic.getAuthenticatedPeerState(fingerprint))
        assertFalse(afterPanic.isPrivateMediaCapable(fingerprint))
    }

    @Test
    fun `migration reads legacy sets lazily, writes v2 atomically, and honors empty v2`() {
        val rotatedFp = fp(1)
        val orphanFp = fp(2)
        prefs.edit()
            .putStringSet(KEY_LEGACY_RECORDS, setOf("${rotatedFp.uppercase()}:0:${keyHex(1).uppercase()}"))
            .putStringSet(KEY_LEGACY_PINS, setOf(rotatedFp.uppercase(), orphanFp.uppercase()))
            .commit()

        assertTrue(manager.isPrivateMediaCapable(rotatedFp))
        assertArrayEquals(key(1), manager.getAuthenticatedSigningKey(rotatedFp))
        assertTrue(manager.isPrivateMediaCapable(orphanFp))
        assertNull(manager.getAuthenticatedPeerState(orphanFp))
        assertNull(prefs.getString(KEY_AUTH_STATE_V2, null))

        storeState(manager, fp(3), key(3))
        assertTrue(prefs.getString(KEY_AUTH_STATE_V2, "")!!.startsWith("$orphanFp:::1\n"))
        assertFalse(prefs.contains(KEY_LEGACY_RECORDS))
        assertFalse(prefs.contains(KEY_LEGACY_PINS))
        assertTrue(manager.isPrivateMediaCapable(rotatedFp))
        assertTrue(manager.isPrivateMediaCapable(orphanFp))

        prefs.edit().putString(KEY_AUTH_STATE_V2, "").putStringSet(KEY_LEGACY_PINS, setOf(orphanFp)).commit()
        assertFalse(manager.isPrivateMediaCapable(orphanFp))
    }

    @Test
    fun `v2 parser skips malformed lines and fails closed on private media bit`() {
        val goodFp = fp(10)
        val badFp = fp(11)
        val orphanFp = fp(12)
        prefs.edit().putString(
            KEY_AUTH_STATE_V2,
            "not-valid\n${badFp.uppercase()}:100:${keyHex(11)}:1\n$goodFp:100:${keyHex(10)}:0\n$orphanFp:::1"
        ).commit()

        assertNull(manager.getAuthenticatedPeerState(badFp))
        assertFalse(manager.isPrivateMediaCapable(badFp))
        assertTrue(manager.isPrivateMediaCapable(goodFp))
        assertArrayEquals(key(10), manager.getAuthenticatedSigningKey(goodFp))
        assertTrue(manager.isPrivateMediaCapable(orphanFp))
        assertNull(manager.getAuthenticatedPeerState(orphanFp))
    }

    @Test
    fun `unprotected cap enforces 1000 limit in LRU order across reload`() {
        val cap = SecureIdentityStateManager.MAX_AUTHENTICATED_PEER_RECORDS
        val cached = SecureIdentityStateManager(prefs, useMemoryCache = true) { emptySet() }
        for (i in 1..cap) storeState(cached, fp(i), key(i))
        storeState(cached, fp(1), key(1))

        SecureIdentityStateManager.dropSharedStorage()
        val reloaded = SecureIdentityStateManager(prefs, useMemoryCache = true) { emptySet() }
        assertEquals(cap, unprotectedCount(emptySet()))

        storeState(reloaded, fp(cap + 1), key(cap + 1))
        assertEquals(cap, unprotectedCount(emptySet()))
        assertNull(reloaded.getAuthenticatedPeerState(fp(2)))
        assertFalse(reloaded.isPrivateMediaCapable(fp(2)))
        assertNotNull(reloaded.getAuthenticatedPeerState(fp(1)))
        assertTrue(reloaded.isPrivateMediaCapable(fp(1)))
        assertNotNull(reloaded.getAuthenticatedPeerState(fp(cap + 1)))
    }

    @Test
    fun `trusted contacts stay exempt while theyFavoritedUs evicts and errors suspend eviction`() {
        val app = RuntimeEnvironment.getApplication()
        val extPrefs = app.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE)
        val favKey = ByteArray(32) { (it + 1).toByte() }
        val remoteKey = ByteArray(32) { (it + 40).toByte() }
        val favFp = manager.generateFingerprint(favKey)
        val remoteFp = manager.generateFingerprint(remoteKey)
        val protected = setOf(favFp, fp(1), fp(2), fp(3))
        var failExternal = false
        val mgr = SecureIdentityStateManager(prefs, useMemoryCache = false) {
            if (failExternal) throw IllegalStateException("external read failed")
            SecureIdentityStateManager.loadExternalProtectedFingerprints(app)
        }
        FavoritesPersistenceService.initializeForTesting(mgr)
        try {
            FavoritesPersistenceService.shared.updateFavoriteStatus(favKey, "Alice", true)
            FavoritesPersistenceService.shared.updatePeerFavoritedUs(remoteKey, true)
            mgr.setVerifiedFingerprint(fp(1).uppercase(), true)
            extPrefs.edit()
                .putStringSet("blocked_users", setOf(fp(2).uppercase(), "invalid"))
                .putStringSet("favorites", setOf(fp(3).uppercase(), "short"))
                .commit()

            listOf(favFp, remoteFp, fp(1), fp(2), fp(3)).forEachIndexed { i, id -> storeState(mgr, id, key(i + 1)) }
            val cap = SecureIdentityStateManager.MAX_AUTHENTICATED_PEER_RECORDS
            for (i in 6..cap + 6) storeState(mgr, fp(i), key(i))
            assertEquals(cap, unprotectedCount(protected))
            protected.forEach { assertTrue(mgr.isPrivateMediaCapable(it)) }
            assertNull(mgr.getAuthenticatedPeerState(remoteFp))

            val favPrefKey = SecureIdentityStateManager.KEY_FAVORITE_RELATIONSHIPS
            val validFavJson = mgr.getSecureValue(favPrefKey)!!
            mgr.storeSecureValue(favPrefKey, "{bad")
            storeState(mgr, fp(cap + 10), key(cap + 10))
            assertEquals(cap + 1, unprotectedCount(protected))

            mgr.storeSecureValue(favPrefKey, validFavJson)
            failExternal = true
            storeState(mgr, fp(cap + 11), key(cap + 11))
            assertEquals(cap + 2, unprotectedCount(protected))

            failExternal = false
            storeState(mgr, fp(cap + 12), key(cap + 12))
            assertEquals(cap, unprotectedCount(protected))
        } finally {
            extPrefs.edit().clear().commit()
            FavoritesPersistenceService.resetForTesting()
        }
    }

    private fun storeState(target: SecureIdentityStateManager, peerFp: String, signingKey: ByteArray) {
        assertTrue(target.storeAuthenticatedPeerState(peerFp, AuthenticatedPeerState(PeerCapabilities.PRIVATE_MEDIA, signingKey)))
    }

    private fun unprotectedCount(protected: Set<String>): Int =
        prefs.getString(KEY_AUTH_STATE_V2, null).orEmpty()
            .split('\n')
            .count { it.length > 64 && it[64] == ':' && it.substring(0, 64) !in protected }

    private fun fp(index: Int): String = "a" + index.toString(16).padStart(63, '0')
    private fun key(index: Int): ByteArray = ByteArray(32) { ((index + it) and 0xFF).toByte() }
    private fun keyHex(index: Int): String = key(index).joinToString("") { "%02x".format(it) }

    private companion object {
        const val KEY_AUTH_STATE_V2 = "authenticated_peer_states_v2"
        const val KEY_LEGACY_RECORDS = "authenticated_peer_states_v1"
        const val KEY_LEGACY_PINS = "private_media_capability_pins_v1"
    }
}
