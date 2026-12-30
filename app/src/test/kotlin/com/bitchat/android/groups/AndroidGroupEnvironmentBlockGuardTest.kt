package com.bitchat.android.groups

import android.app.Application
import android.content.Context
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.DataManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AndroidGroupEnvironmentBlockGuardTest {
    private val app: Application by lazy { RuntimeEnvironment.getApplication() }
    private val dataManager: DataManager by lazy { DataManager(app) }
    private val env: AndroidGroupEnvironment by lazy {
        AndroidGroupEnvironment(app, object : GroupEngineHost {
            override fun post(action: () -> Unit) = action()
            override fun canSendCrewLocation(conversationID: String) = true
            override fun isGroupActive(conversationID: String) = true
        })
    }
    private val bobFingerprint = "aa".repeat(32)
    private val bobPubkey = "ab".repeat(32)

    @Test
    fun `block checks refresh fingerprint, direct Nostr, and cached favorite Nostr pubkey blocks`() {
        assertFalse(env.isBlocked(bobFingerprint))
        assertFalse(env.isNostrRecipientAllowed(bobFingerprint, "   "))
        dataManager.addGeohashBlockedUser(bobPubkey)
        assertFalse(env.isBlocked(bobFingerprint))
        assertTrue(env.isBlocked(bobFingerprint, bobPubkey.uppercase()))
        assertFalse(env.isNostrRecipientAllowed(bobFingerprint, bobPubkey.uppercase()))
        dataManager.removeGeohashBlockedUser(bobPubkey)
        dataManager.addBlockedUser(bobFingerprint)
        assertTrue(env.isBlocked(bobFingerprint))
        assertFalse(env.isNostrRecipientAllowed(bobFingerprint, bobPubkey))
        dataManager.removeBlockedUser(bobFingerprint)

        val bobNoiseKey = ByteArray(32) { 0x42 }
        val bobFp = ContactIdentityResolver.fingerprintHex(bobNoiseKey)
        val altPubkey = "ef".repeat(32)
        val prefs = app.getSharedPreferences("test_group_env_favorites", Context.MODE_PRIVATE)
        FavoritesPersistenceService.initializeForTesting(SecureIdentityStateManager(prefs, testOnly = true))
        try {
            FavoritesPersistenceService.shared.updateFavoriteStatus(bobNoiseKey, "bob", true)
            FavoritesPersistenceService.shared.updateNostrPublicKey(bobNoiseKey, bobPubkey)
            dataManager.addGeohashBlockedUser(bobPubkey.uppercase())
            assertTrue(env.isBlocked(bobFp))
            assertFalse(env.isNostrRecipientAllowed(bobFp, altPubkey))
            // Favorites listener invalidates cached blocked fingerprints on key change.
            FavoritesPersistenceService.shared.updateNostrPublicKey(bobNoiseKey, altPubkey)
            assertFalse(env.isBlocked(bobFp))
            assertTrue(env.isNostrRecipientAllowed(bobFp, altPubkey))
        } finally {
            FavoritesPersistenceService.resetForTesting()
        }
    }

    @Test
    fun `all Nostr publish entry points enforce blocks before reading identity`() {
        val spiedEnv = spy(env)
        val cid = "group_" + "01".repeat(16)
        val payload = byteArrayOf(1, 2, 3, 4)
        doReturn("0123456789abcdef").whenever(spiedEnv).myPeerID
        doReturn(null).whenever(spiedEnv).myNostrIdentity()
        val calls = listOf<((Boolean) -> Unit) -> Unit>(
            { spiedEnv.sendStateViaNostr(payload, PendingState.KEY_UPDATE, bobPubkey, cid, bobFingerprint, it) },
            { spiedEnv.sendMessageViaNostr(payload, bobPubkey, cid, bobFingerprint, it) },
            { spiedEnv.sendEphemeralMessageViaNostr(cid, payload, bobPubkey, bobFingerprint, it) }
        )
        listOf(true to false, false to true, false to false).forEach { (blockFp, blockKey) ->
            dataManager.removeBlockedUser(bobFingerprint)
            dataManager.removeGeohashBlockedUser(bobPubkey)
            if (blockFp) dataManager.addBlockedUser(bobFingerprint)
            if (blockKey) dataManager.addGeohashBlockedUser(bobPubkey)
            calls.forEach { invoke ->
                clearInvocations(spiedEnv)
                val out = mutableListOf<Boolean>()
                invoke { out += it }
                assertEquals(listOf(false), out)
                verify(spiedEnv, if (blockFp || blockKey) never() else times(1)).myNostrIdentity()
            }
        }
    }
}
