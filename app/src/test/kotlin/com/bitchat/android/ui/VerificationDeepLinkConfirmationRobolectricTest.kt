package com.bitchat.android.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.bitchat.android.MainActivity
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.navigation.AppNavigator
import com.bitchat.android.navigation.ChatRoute
import com.bitchat.android.navigation.VerificationRoute
import com.bitchat.android.noise.NoiseSession
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.VerificationService
import com.bitchat.android.util.hexEncodedString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.security.SecureRandom
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VerificationDeepLinkConfirmationRobolectricTest {

    private lateinit var scope: CoroutineScope
    private lateinit var state: ChatState
    private lateinit var identityManager: SecureIdentityStateManager
    private lateinit var encryptionService: InMemoryEd25519EncryptionService

    private class InMemoryEd25519EncryptionService :
        EncryptionService(RuntimeEnvironment.getApplication()) {
        override fun initialize() {
            // Populate in-memory Ed25519 keys to avoid AndroidKeyStore in JVM tests.
            val pair = Ed25519KeyPairGenerator().apply {
                init(Ed25519KeyGenerationParameters(SecureRandom()))
            }.generateKeyPair()
            EncryptionService::class.java.getDeclaredField("ed25519PrivateKey").apply {
                isAccessible = true
                set(this@InMemoryEd25519EncryptionService, pair.private)
            }
            EncryptionService::class.java.getDeclaredField("ed25519PublicKey").apply {
                isAccessible = true
                set(this@InMemoryEd25519EncryptionService, pair.public)
            }
        }
    }

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        state = ChatState(scope)
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences(
            "verification-deeplink-test-${UUID.randomUUID()}",
            Context.MODE_PRIVATE
        )
        identityManager = SecureIdentityStateManager(prefs, testOnly = true)
        encryptionService = InMemoryEd25519EncryptionService()
        VerificationService.configure(encryptionService)
    }

    @After
    fun tearDown() {
        VerificationService::class.java.getDeclaredField("encryptionServiceRef").apply {
            isAccessible = true
            set(VerificationService, null)
        }
        scope.cancel()
    }

    private fun createSignedPeerQr(
        noiseKey: ByteArray = ByteArray(32) { (it + 7).toByte() },
        nickname: String = "spoofed-peer",
        npub: String? = null,
        tsSeconds: Long = System.currentTimeMillis() / 1000L
    ): VerificationService.VerificationQR {
        val unsigned = VerificationService.VerificationQR(
            v = 1,
            noiseKeyHex = noiseKey.hexEncodedString(),
            signKeyHex = encryptionService.getSigningPublicKey()!!.hexEncodedString(),
            npub = npub,
            nickname = nickname,
            ts = tsSeconds,
            nonceB64 = "AAAAAAAAAAAAAAAAAAAAAA",
            sigHex = ""
        )
        val sig = encryptionService.signData(unsigned.canonicalBytes())!!
        return unsigned.copy(sigHex = sig.hexEncodedString())
    }

    private fun peerInfo(
        peerID: String,
        nickname: String,
        noiseKey: ByteArray,
        isConnected: Boolean = true,
        isDirectConnection: Boolean
    ): PeerInfo = PeerInfo(
        id = peerID,
        nickname = nickname,
        isConnected = isConnected,
        isDirectConnection = isDirectConnection,
        noisePublicKey = noiseKey.copyOf(),
        signingPublicKey = null,
        isVerifiedNickname = false,
        lastSeen = 1_700_000_000_000L
    )

    private fun createHandler(
        meshService: MeshService,
        blockedFingerprints: MutableSet<String> = mutableSetOf(),
        blockedPeerIds: MutableSet<String> = mutableSetOf(),
        blockedNostrPubkeys: MutableSet<String> = mutableSetOf(),
        notificationManager: NotificationManager = mock()
    ): VerificationHandler = VerificationHandler(
        context = RuntimeEnvironment.getApplication(),
        scope = scope,
        getMeshService = { meshService },
        identityManager = identityManager,
        state = state,
        notificationManager = notificationManager,
        messageManager = MessageManager(state),
        isUserBlocked = { fp -> blockedFingerprints.any { it.equals(fp, ignoreCase = true) } },
        isPeerBlocked = { pid -> pid in blockedPeerIds },
        isNostrPubkeyBlocked = { hex -> blockedNostrPubkeys.any { it.equals(hex, ignoreCase = true) } }
    )

    @Test
    fun `bitchat verify deep link queues confirmation instead of starting QR verification`() {
        val freshQr = createSignedPeerQr()
        val expiredQr = createSignedPeerQr(tsSeconds = (System.currentTimeMillis() / 1000L) - 3_600L)
        assertNotNull(VerificationService.verifyScannedQR(freshQr.toUrlString()))

        val mockViewModel = mock<ChatViewModel>()
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        val viewModelDelegateField = MainActivity::class.java.getDeclaredField("chatViewModel\$delegate")
        viewModelDelegateField.isAccessible = true
        viewModelDelegateField.set(activity, lazyOf(mockViewModel))

        val navigator = AppNavigator().apply { initializeIfEmpty(ChatRoute) }
        val handleMethod = MainActivity::class.java.getDeclaredMethod(
            "handleVerificationIntent",
            Intent::class.java,
            AppNavigator::class.java
        )
        handleMethod.isAccessible = true

        handleMethod.invoke(activity, Intent(Intent.ACTION_VIEW, Uri.parse(freshQr.toUrlString())), navigator)
        assertEquals(VerificationRoute(peerID = null), navigator.top)
        verify(mockViewModel).requestDeepLinkVerification(freshQr)
        verify(mockViewModel, never()).beginQRVerification(any())

        handleMethod.invoke(activity, Intent(Intent.ACTION_VIEW, Uri.parse(expiredQr.toUrlString())), navigator)
        verify(mockViewModel).dismissDeepLinkVerification()
        verify(mockViewModel, never()).beginQRVerification(any())
    }

    @Test
    fun `deep link confirmation uses live peer metadata without leaking raw peer IDs and starts only after confirm`() {
        val peerID = "1122334455667788"
        val noiseKey = ByteArray(32) { (it + 11).toByte() }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val qr = createSignedPeerQr(noiseKey = noiseKey, nickname = "SpoofedAlice")

        val meshService = mock<MeshService>()
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "RealRelayPeer", noiseKey = noiseKey, isDirectConnection = false)
        )
        whenever(meshService.getPeerFingerprint(peerID)).thenReturn(fingerprint)
        whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Established)
        state.setConnectedPeers(listOf(peerID))

        val handler = createHandler(meshService)
        assertTrue(handler.requestDeepLinkVerification(qr))

        val prompt = handler.pendingDeepLinkVerification.value
        assertNotNull(prompt)
        assertEquals("RealRelayPeer", prompt!!.liveNickname)
        assertEquals(fingerprint, prompt.fingerprint)
        assertFalse(prompt.isDirectConnection)
        assertNull(identityManager.getCachedFingerprintNickname(fingerprint))
        verify(meshService, never()).sendVerifyChallenge(any(), any(), any())
        verify(meshService, never()).initiateNoiseHandshake(any())

        // Raw 16-hex peerID fallback before an announce arrives never leaks into the dialog title.
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = peerID, noiseKey = noiseKey, isDirectConnection = false)
        )
        assertTrue(handler.requestDeepLinkVerification(qr))
        val anonymousPrompt = handler.pendingDeepLinkVerification.value!!
        assertEquals(unknownPersonLabel(RuntimeEnvironment.getApplication()), anonymousPrompt.liveNickname)

        handler.dismissDeepLinkVerification(anonymousPrompt.requestId)
        assertNull(handler.pendingDeepLinkVerification.value)
        assertFalse(handler.confirmDeepLinkVerification(anonymousPrompt.requestId))
        verify(meshService, never()).sendVerifyChallenge(any(), any(), any())

        assertTrue(handler.requestDeepLinkVerification(qr))
        val secondPrompt = handler.pendingDeepLinkVerification.value!!
        assertTrue(handler.confirmDeepLinkVerification(secondPrompt.requestId))
        assertNull(handler.pendingDeepLinkVerification.value)
        assertNull(identityManager.getCachedFingerprintNickname(fingerprint))
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerID), eq(qr.noiseKeyHex), any())
        assertFalse(handler.confirmDeepLinkVerification(secondPrompt.requestId))
    }

    @Test
    fun `disconnected peer deep link and clearForPanic fail closed and clear pending state`() {
        val peerID = "aabbccddeeff0011"
        val noiseKey = ByteArray(32) { (it + 21).toByte() }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val connectedQr = createSignedPeerQr(noiseKey = noiseKey, nickname = "NearbyPeer")
        val unknownQr = createSignedPeerQr(noiseKey = ByteArray(32) { (it + 99).toByte() })

        val meshService = mock<MeshService>()
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "NearbyPeer", noiseKey = noiseKey, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(peerID)).thenReturn(fingerprint)
        whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Uninitialized)
        state.setConnectedPeers(listOf(peerID))

        val handler = createHandler(meshService)
        assertTrue(handler.requestDeepLinkVerification(connectedQr))
        assertTrue(handler.pendingDeepLinkVerification.value!!.isDirectConnection)

        // Unknown Noise key clears stale prompt.
        assertFalse(handler.requestDeepLinkVerification(unknownQr))
        assertNull(handler.pendingDeepLinkVerification.value)

        // Peer still listed in connectedPeers with isConnected = false (transport stopping/disabled) fails closed.
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(
                peerID,
                nickname = "NearbyPeer",
                noiseKey = noiseKey,
                isConnected = false,
                isDirectConnection = false
            )
        )
        assertFalse(handler.requestDeepLinkVerification(connectedQr))
        assertFalse(handler.beginQRVerification(connectedQr))
        assertNull(handler.pendingDeepLinkVerification.value)

        // clearForPanic wipes pending deep-link prompt, unsent pending challenges, and verified fingerprints.
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "NearbyPeer", noiseKey = noiseKey, isDirectConnection = true)
        )
        handler.verifyFingerprintValue(fingerprint)
        assertTrue(handler.beginQRVerification(connectedQr))
        assertTrue(handler.requestDeepLinkVerification(connectedQr))
        val panicPromptId = handler.pendingDeepLinkVerification.value!!.requestId
        handler.clearForPanic()
        assertNull(handler.pendingDeepLinkVerification.value)
        assertFalse(handler.hasUnsentPendingVerifications.value)
        assertTrue(handler.verifiedFingerprints.value.isEmpty())
        assertFalse(handler.confirmDeepLinkVerification(panicPromptId))
        verify(meshService, never()).sendVerifyChallenge(any(), any(), any())
    }

    @Test
    fun `blocked peer by fingerprint or Nostr key is rejected across request, confirm, scan, handshake, and response`() {
        val peerID = "deadbeef01020304"
        val noiseKey = ByteArray(32) { (it + 31).toByte() }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val nostrPubkeyHex = "55".repeat(32)
        val npub = ContactIdentityResolver.npubFromHex(nostrPubkeyHex)!!
        val qr = createSignedPeerQr(noiseKey = noiseKey, nickname = "BlockedPeer", npub = npub)
        val blockedFingerprints = mutableSetOf(fingerprint)
        val blockedPeerIds = mutableSetOf<String>()
        val blockedNostrPubkeys = mutableSetOf<String>()

        val meshService = mock<MeshService>()
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "BlockedPeer", noiseKey = noiseKey, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(peerID)).thenReturn(fingerprint)
        whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Uninitialized)
        state.setConnectedPeers(listOf(peerID))

        val notificationManager = mock<NotificationManager>()
        val handler = createHandler(
            meshService,
            blockedFingerprints,
            blockedPeerIds,
            blockedNostrPubkeys,
            notificationManager
        )

        // Inbound verify challenge from a blocked peer (Noise or Nostr) drops without reply or mutual toast.
        val myNoiseKey = ByteArray(32) { (it + 61).toByte() }
        whenever(meshService.getStaticNoisePublicKey()).thenReturn(myNoiseKey)
        handler.verifyFingerprintValue(fingerprint)
        val challengePayload = VerificationService.buildVerifyChallenge(
            myNoiseKey.hexEncodedString(),
            ByteArray(16) { 0x42 }
        )
        handler.didReceiveVerifyChallenge(peerID, challengePayload)
        blockedFingerprints.clear()
        blockedPeerIds.add(peerID)
        handler.didReceiveVerifyChallenge(peerID, challengePayload)
        verify(meshService, never()).sendVerifyResponse(any(), any(), any())
        verify(notificationManager, never()).showVerificationNotification(any(), any(), any())
        assertTrue(state.privateChats.value[peerID].isNullOrEmpty())
        handler.unverifyFingerprintValue(fingerprint)
        blockedPeerIds.clear()
        blockedFingerprints.add(fingerprint)

        // Already blocked by fingerprint, peer-level Nostr link, or signed QR npub.
        assertFalse(handler.requestDeepLinkVerification(qr))
        assertFalse(handler.beginQRVerification(qr))
        blockedFingerprints.clear()
        blockedPeerIds.add(peerID)
        assertFalse(handler.requestDeepLinkVerification(qr))
        assertFalse(handler.beginQRVerification(qr))
        blockedPeerIds.clear()
        blockedNostrPubkeys.add(nostrPubkeyHex)
        assertFalse(handler.requestDeepLinkVerification(qr))
        assertFalse(handler.beginQRVerification(qr))
        verify(meshService, never()).sendVerifyChallenge(any(), any(), any())
        verify(meshService, never()).initiateNoiseHandshake(any())

        // Blocked via Nostr while confirmation dialog is open: confirm fails closed.
        blockedNostrPubkeys.clear()
        assertTrue(handler.requestDeepLinkVerification(qr))
        val prompt = handler.pendingDeepLinkVerification.value!!
        blockedNostrPubkeys.add(nostrPubkeyHex)
        assertFalse(handler.confirmDeepLinkVerification(prompt.requestId))
        assertNull(handler.pendingDeepLinkVerification.value)
        verify(meshService, never()).initiateNoiseHandshake(any())

        // Blocked via Nostr after beginQRVerification while handshake is pending: deferred send drops it.
        blockedNostrPubkeys.clear()
        assertTrue(handler.beginQRVerification(qr))
        assertTrue(handler.hasUnsentPendingVerifications.value)
        blockedNostrPubkeys.add(nostrPubkeyHex)
        handler.sendPendingVerificationIfNeeded(peerID)
        assertFalse(handler.hasUnsentPendingVerifications.value)
        verify(meshService, never()).sendVerifyChallenge(any(), any(), any())

        // Blocked via Nostr while challenge is in flight: valid signed response does not mark verified.
        blockedNostrPubkeys.clear()
        whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Established)
        assertTrue(handler.beginQRVerification(qr))
        val nonceCaptor = argumentCaptor<ByteArray>()
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerID), eq(qr.noiseKeyHex), nonceCaptor.capture())
        blockedNostrPubkeys.add(nostrPubkeyHex)
        val responsePayload = VerificationService.buildVerifyResponse(qr.noiseKeyHex, nonceCaptor.firstValue)!!
        handler.didReceiveVerifyResponse(peerID, responsePayload)
        assertFalse(identityManager.isVerifiedFingerprint(fingerprint))
        assertFalse(handler.verifiedFingerprints.value.contains(fingerprint))
    }

    @Test
    fun `confirmDeepLinkVerification rejects when another QR challenge is already pending`() {
        val peerID = "0123456789abcdef"
        val noiseKey = ByteArray(32) { (it + 41).toByte() }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val priorQr = createSignedPeerQr(noiseKey = noiseKey, nickname = "PriorPeer")
        val secondQr = priorQr.copy(signKeyHex = "cd".repeat(32))

        val meshService = mock<MeshService>()
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "Peer", noiseKey = noiseKey, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(peerID)).thenReturn(fingerprint)
        whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Established)
        state.setConnectedPeers(listOf(peerID))

        val handler = createHandler(meshService)
        assertTrue(handler.beginQRVerification(priorQr))
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerID), eq(priorQr.noiseKeyHex), any())

        assertTrue(handler.requestDeepLinkVerification(secondQr))
        val prompt = handler.pendingDeepLinkVerification.value!!
        assertFalse(handler.confirmDeepLinkVerification(prompt.requestId))
        assertNull(handler.pendingDeepLinkVerification.value)
        verify(meshService, times(1)).sendVerifyChallenge(any(), any(), any())
    }

    @Test
    fun `confirmDeepLinkVerification invalidates stale prompt when connection path changes`() {
        val peerID = "fedcba9876543210"
        val noiseKey = ByteArray(32) { (it + 51).toByte() }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val qr = createSignedPeerQr(noiseKey = noiseKey, nickname = "NearbyPeer")

        val meshService = mock<MeshService>()
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "NearbyPeer", noiseKey = noiseKey, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(peerID)).thenReturn(fingerprint)
        whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Established)
        state.setConnectedPeers(listOf(peerID))

        val handler = createHandler(meshService)
        assertTrue(handler.requestDeepLinkVerification(qr))
        val prompt = handler.pendingDeepLinkVerification.value!!
        assertTrue(prompt.isDirectConnection)

        // Peer falls back from direct nearby link to relayed path before confirmation.
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "NearbyPeer", noiseKey = noiseKey, isDirectConnection = false)
        )
        assertFalse(handler.confirmDeepLinkVerification(prompt.requestId))
        assertNull(handler.pendingDeepLinkVerification.value)
        verify(meshService, never()).sendVerifyChallenge(any(), any(), any())
        verify(meshService, never()).initiateNoiseHandshake(any())

        // A fresh prompt reflects the relayed path and succeeds when the path stays unchanged.
        assertTrue(handler.requestDeepLinkVerification(qr))
        val relayedPrompt = handler.pendingDeepLinkVerification.value!!
        assertFalse(relayedPrompt.isDirectConnection)
        assertTrue(handler.confirmDeepLinkVerification(relayedPrompt.requestId))
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerID), eq(qr.noiseKeyHex), any())
    }
}
