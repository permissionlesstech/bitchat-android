package com.bitchat.android.chat

import android.content.Context
import android.os.Build
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.conversations.GeohashAliasRegistry
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.services.FavoritesAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.conversations.AppStateStore

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class VerificationHandlerNostrPrefixTest {

    private lateinit var scope: CoroutineScope
    private lateinit var state: ChatState
    private lateinit var identityManager: SecureIdentityStateManager

    @Before
    fun setUp() {
        GeohashAliasRegistry.clear()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        state = ChatState(scope, AppStateStore)
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences(
            "verification-handler-test-${UUID.randomUUID()}",
            Context.MODE_PRIVATE
        )
        identityManager = SecureIdentityStateManager(prefs, testOnly = true)
    }

    @After
    fun tearDown() {
        GeohashAliasRegistry.clear()
        scope.cancel()
    }

    private fun createHandler(noiseKeysByPubkey: Map<String, ByteArray>): VerificationHandler {
        val context = RuntimeEnvironment.getApplication()
        return VerificationHandler(
            context = context,
            scope = scope,
            getMeshService = { mock<MeshService>() },
            identityManager = identityManager,
            state = state,
            notificationManager = mock<NotificationManager>(),
            messageManager = MessageManager(state, AppStateStore),
            favoritesAccess = FavoritesAccess(context),
            appStateStore = AppStateStore,
            findNoiseKeyByNostrPubkey = { pubHex -> noiseKeysByPubkey[pubHex.lowercase()] }
        )
    }

    @Test
    fun `multiple aliases pointing to the same pubkey resolve uniquely regardless of hex case`() {
        val pubkey = "deadbeef" + "1".repeat(56)
        val noiseKey = ByteArray(32) { (it + 1).toByte() }
        val expectedFingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)

        GeohashAliasRegistry.put("nostr_deadbeef11111111", pubkey)
        GeohashAliasRegistry.put("temp_alias_same_user", pubkey.uppercase())

        val handler = createHandler(mapOf(pubkey to noiseKey))

        assertEquals(expectedFingerprint, handler.getPeerFingerprintForDisplay("nostr:deadbeef"))
        assertEquals(expectedFingerprint, handler.getPeerFingerprintForDisplay("nostr:${pubkey.uppercase()}"))
    }

    @Test
    fun `ambiguous prefix matching two distinct pubkeys returns null`() {
        val firstPubkey = "cafebabe" + "a".repeat(56)
        val secondPubkey = "cafebabe" + "b".repeat(56)
        val firstNoiseKey = ByteArray(32) { 0x11 }
        val secondNoiseKey = ByteArray(32) { 0x22 }

        GeohashAliasRegistry.put("nostr_cafebabeaaaaaaaa", firstPubkey)
        GeohashAliasRegistry.put("nostr_cafebabebbbbbbbb", secondPubkey)

        val handler = createHandler(
            mapOf(
                firstPubkey to firstNoiseKey,
                secondPubkey to secondNoiseKey
            )
        )

        assertNull(handler.getPeerFingerprintForDisplay("nostr:cafebabe"))
        assertNull(handler.getPeerFingerprintForDisplay("nostr:"))
        assertEquals(
            ContactIdentityResolver.fingerprintHex(firstNoiseKey),
            handler.getPeerFingerprintForDisplay("nostr:$firstPubkey")
        )
    }

    @Test
    fun `somebody without a known name is unknown, never part of their fingerprint`() {
        val handler = createHandler(emptyMap())
        val fingerprint = "ab12cd34".repeat(8)

        assertEquals("Unknown", handler.resolvePeerDisplayNameForFingerprint(fingerprint))
        // Asking twice must not turn a fallback into a remembered name.
        assertEquals("Unknown", handler.resolvePeerDisplayNameForFingerprint(fingerprint))
    }
}
