package com.bitchat.android.services

import android.content.Context
import android.os.Build
import com.bitchat.android.identity.SecureIdentityStateManager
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
        val peer = PeerInfo(
            id = peerID, nickname = "fixture-name", isConnected = true,
            isDirectConnection = true, noisePublicKey = ByteArray(32) { 1 },
            signingPublicKey = null, isVerifiedNickname = false, lastSeen = 0L,
        )
        var scans = 0
        val mesh = object : MeshPeers {
            override fun getPeerInfo(peerID: String) = peer.takeIf { it.id == peerID }

            override fun getPeerNicknames(): Map<String, String> {
                scans++
                return mapOf(peerID to peer.nickname)
            }
        }
        ContactDirectory.initialize(RuntimeEnvironment.getApplication()) { mesh }

        val resolution = ContactDirectory.resolve(peerID)

        assertEquals(peerID, resolution.meshPeerID)
        assertEquals("fixture-name", resolution.displayName)
        assertEquals(0, scans)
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
}
