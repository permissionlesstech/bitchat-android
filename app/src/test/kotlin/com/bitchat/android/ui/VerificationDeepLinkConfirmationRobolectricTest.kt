package com.bitchat.android.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.VerificationDeepLinkGate
import com.bitchat.android.navigation.SessionDialogs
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.security.SecureRandom
import java.util.UUID

/** AlertDialogs resolve Material strings through the host Activity, and unit tests lack merged app resources. */
class DeepLinkDialogTestActivity : ComponentActivity() {
    private val resourcesWithEnglish by lazy {
        val english = EnglishResources(super.getResources())
        @Suppress("DEPRECATION")
        object : Resources(english.assets, english.displayMetrics, english.configuration) {
            override fun getText(id: Int): CharSequence =
                try { english.getText(id) } catch (_: NotFoundException) { "Dialog" }
            override fun getString(id: Int): String = getText(id).toString()
            override fun getString(id: Int, vararg formatArgs: Any?): String = getString(id).format(*formatArgs)
        }
    }

    override fun getResources(): Resources = resourcesWithEnglish
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VerificationDeepLinkConfirmationRobolectricTest {

    private val composeRule = createAndroidComposeRule<DeepLinkDialogTestActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(object : ExternalResource() {
            override fun before() {
                val app = RuntimeEnvironment.getApplication()
                shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, DeepLinkDialogTestActivity::class.java))
            }
        })
        .around(composeRule)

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
        tsSeconds: Long = System.currentTimeMillis() / 1000L,
        signer: EncryptionService = encryptionService
    ): VerificationService.VerificationQR {
        val unsigned = VerificationService.VerificationQR(
            v = 1,
            noiseKeyHex = noiseKey.hexEncodedString(),
            signKeyHex = signer.getSigningPublicKey()!!.hexEncodedString(),
            npub = npub,
            nickname = nickname,
            ts = tsSeconds,
            nonceB64 = "AAAAAAAAAAAAAAAAAAAAAA",
            sigHex = ""
        )
        val sig = signer.signData(unsigned.canonicalBytes())!!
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

    // Match QrScanTest: unit tests run without the app's compiled string resources.
    private fun contextWithFallbackStrings(): Context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getResources(): Resources = mock(defaultAnswer = { invocation ->
            if (invocation.method.returnType == String::class.java) {
                if (invocation.arguments.firstOrNull() == R.string.unknown) "Unknown" else ""
            } else {
                null
            }
        })
    }

    private fun createHandler(
        meshService: MeshService,
        blockedFingerprints: MutableSet<String> = mutableSetOf(),
        blockedPeerIds: MutableSet<String> = mutableSetOf(),
        blockedNostrPubkeys: MutableSet<String> = mutableSetOf(),
        notificationManager: NotificationManager = mock(),
        handlerScope: CoroutineScope = scope,
        nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
        elapsedMs: () -> Long = { 1_000L }
    ): VerificationHandler = VerificationHandler(
        context = contextWithFallbackStrings(),
        scope = handlerScope,
        getMeshService = { meshService },
        identityManager = identityManager,
        state = state,
        notificationManager = notificationManager,
        messageManager = MessageManager(state),
        isUserBlocked = { fp -> blockedFingerprints.any { it.equals(fp, ignoreCase = true) } },
        isPeerBlocked = { pid -> pid in blockedPeerIds },
        isNostrPubkeyBlocked = { hex -> blockedNostrPubkeys.any { it.equals(hex, ignoreCase = true) } },
        nowSeconds = nowSeconds,
        elapsedMs = elapsedMs
    )

    @Test
    fun `bitchat verify deep link forwards raw URI to confirmation instead of auto-scanning`() {
        val freshUrl = createSignedPeerQr().toUrlString()
        val expiredUrl = createSignedPeerQr(tsSeconds = (System.currentTimeMillis() / 1000L) - 3_600L).toUrlString()
        assertTrue(VerificationService.readScannedQR(freshUrl) is VerificationService.ScannedQR.Valid)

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

        handleMethod.invoke(activity, Intent(Intent.ACTION_VIEW, Uri.parse(freshUrl)), navigator)
        assertEquals(VerificationRoute(peerID = null), navigator.top)
        verify(mockViewModel).requestDeepLinkVerification(freshUrl)
        verify(mockViewModel, never()).scanQR(any())

        handleMethod.invoke(activity, Intent(Intent.ACTION_VIEW, Uri.parse(expiredUrl)), navigator)
        verify(mockViewModel).requestDeepLinkVerification(expiredUrl)
        verify(mockViewModel, never()).scanQR(any())
    }

    @Test
    fun `deep link confirmation uses live peer metadata without leaking raw peer IDs and reports scan progress`() = runTest {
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

        val handlerScope = TestScope(UnconfinedTestDispatcher(testScheduler)).backgroundScope
        val handler = createHandler(meshService, handlerScope = handlerScope)
        assertTrue(handler.requestDeepLinkVerification(qr.toUrlString()))

        val prompt = handler.pendingDeepLinkVerification.value
        assertNotNull(prompt)
        assertEquals("RealRelayPeer", prompt!!.liveNickname)
        assertEquals(fingerprint, prompt.fingerprint)
        assertFalse(prompt.isDirectConnection)
        assertNull(handler.qrScan.value)
        assertNull(identityManager.getCachedFingerprintNickname(fingerprint))
        verify(meshService, never()).sendVerifyChallenge(any(), any(), any())
        verify(meshService, never()).initiateNoiseHandshake(any())

        // Raw 16-hex peerID (including padded) and padded "unknown" never leak into the dialog title.
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "  $peerID  ", noiseKey = noiseKey, isDirectConnection = false)
        )
        assertTrue(handler.requestDeepLinkVerification(qr.toUrlString()))
        val anonymousPrompt = handler.pendingDeepLinkVerification.value!!
        assertEquals(unknownPersonLabel(RuntimeEnvironment.getApplication()), anonymousPrompt.liveNickname)
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "  unknown  ", noiseKey = noiseKey, isDirectConnection = false)
        )
        assertTrue(handler.requestDeepLinkVerification(qr.toUrlString()))
        val unknownPrompt = handler.pendingDeepLinkVerification.value!!
        assertEquals(unknownPersonLabel(RuntimeEnvironment.getApplication()), unknownPrompt.liveNickname)

        handler.dismissDeepLinkVerification(unknownPrompt.requestId)
        assertNull(handler.pendingDeepLinkVerification.value)
        assertFalse(handler.confirmDeepLinkVerification(unknownPrompt.requestId))
        verify(meshService, never()).sendVerifyChallenge(any(), any(), any())

        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "RealRelayPeer", noiseKey = noiseKey, isDirectConnection = false)
        )
        assertTrue(handler.requestDeepLinkVerification(qr.toUrlString()))
        val secondPrompt = handler.pendingDeepLinkVerification.value!!
        assertTrue(handler.confirmDeepLinkVerification(secondPrompt.requestId))
        assertNull(handler.pendingDeepLinkVerification.value)
        assertEquals(QrScan.Checking("RealRelayPeer"), handler.qrScan.value)
        assertNull(identityManager.getCachedFingerprintNickname(fingerprint))

        val nonceCaptor = argumentCaptor<ByteArray>()
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerID), eq(qr.noiseKeyHex), nonceCaptor.capture())
        assertFalse(handler.confirmDeepLinkVerification(secondPrompt.requestId))

        // After 20s without an answer, NoAnswer uses the trusted live name and a late answer still verifies.
        advanceTimeBy(20_001L)
        assertEquals(QrScan.NoAnswer("RealRelayPeer"), handler.qrScan.value)
        val responsePayload = VerificationService.buildVerifyResponse(qr.noiseKeyHex, nonceCaptor.firstValue)!!
        handler.didReceiveVerifyResponse(peerID, responsePayload)
        assertEquals(QrScan.Verified("RealRelayPeer"), handler.qrScan.value)
        assertTrue(handler.verifiedFingerprints.value.contains(fingerprint))
    }

    @Test
    fun `rejected deep links preserve scanner feedback and valid deep links clear stale results`() {
        val myNoiseKey = ByteArray(32) { (it + 61).toByte() }
        val peerID = "2233445566778899"
        val noiseKey = ByteArray(32) { (it + 71).toByte() }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val connectedQr = createSignedPeerQr(noiseKey = noiseKey, nickname = "ConnectedPeer")
        val ownQr = createSignedPeerQr(noiseKey = myNoiseKey, nickname = "Self")
        val expiredQr = createSignedPeerQr(
            noiseKey = noiseKey,
            nickname = "ExpiredPeer",
            tsSeconds = (System.currentTimeMillis() / 1000L) - 3_600L
        )
        val disconnectedQr = createSignedPeerQr(noiseKey = ByteArray(32) { (it + 99).toByte() }, nickname = "Away")

        val meshService = mock<MeshService>()
        whenever(meshService.getStaticNoisePublicKey()).thenReturn(myNoiseKey)
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "ConnectedPeer", noiseKey = noiseKey, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(peerID)).thenReturn(fingerprint)
        whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Uninitialized)
        state.setConnectedPeers(listOf(peerID))

        val handler = createHandler(meshService)
        assertTrue(handler.requestDeepLinkVerification(connectedQr.toUrlString()))
        assertNotNull(handler.pendingDeepLinkVerification.value)

        assertFalse(handler.requestDeepLinkVerification("https://example.com"))
        assertNull(handler.pendingDeepLinkVerification.value)
        assertEquals(QrScan.NotACode, handler.qrScan.value)

        assertTrue(handler.requestDeepLinkVerification(connectedQr.toUrlString()))
        assertNull(handler.qrScan.value)

        assertFalse(handler.requestDeepLinkVerification(expiredQr.toUrlString()))
        assertNull(handler.pendingDeepLinkVerification.value)
        assertEquals(QrScan.Expired, handler.qrScan.value)

        assertFalse(handler.requestDeepLinkVerification(ownQr.toUrlString()))
        assertEquals(QrScan.OwnCode, handler.qrScan.value)

        assertFalse(handler.requestDeepLinkVerification(disconnectedQr.toUrlString()))
        assertEquals(QrScan.NotConnected("Away"), handler.qrScan.value)

        // Peer disconnects while confirmation prompt is open: confirm reports trusted live name.
        assertTrue(handler.requestDeepLinkVerification(connectedQr.toUrlString()))
        assertNull(handler.qrScan.value)
        val promptId = handler.pendingDeepLinkVerification.value!!.requestId
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(
                peerID,
                nickname = "ConnectedPeer",
                noiseKey = noiseKey,
                isConnected = false,
                isDirectConnection = false
            )
        )
        assertFalse(handler.confirmDeepLinkVerification(promptId))
        assertEquals(QrScan.NotConnected("ConnectedPeer"), handler.qrScan.value)
        verify(meshService, never()).sendVerifyChallenge(any(), any(), any())
        verify(meshService, never()).initiateNoiseHandshake(any())
    }

    @Test
    fun `disconnected peer and clearForPanic fail closed and clear scanner timeout state`() = runTest {
        val peerID = "aabbccddeeff0011"
        val noiseKey = ByteArray(32) { (it + 21).toByte() }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val connectedQr = createSignedPeerQr(noiseKey = noiseKey, nickname = "NearbyPeer")

        val meshService = mock<MeshService>()
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "NearbyPeer", noiseKey = noiseKey, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(peerID)).thenReturn(fingerprint)
        whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Uninitialized)
        state.setConnectedPeers(listOf(peerID))

        val handlerScope = TestScope(UnconfinedTestDispatcher(testScheduler)).backgroundScope
        val handler = createHandler(meshService, handlerScope = handlerScope)

        // Peer still listed in connectedPeers with isConnected = false fails closed for both entry points.
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(
                peerID,
                nickname = "NearbyPeer",
                noiseKey = noiseKey,
                isConnected = false,
                isDirectConnection = false
            )
        )
        assertFalse(handler.requestDeepLinkVerification(connectedQr.toUrlString()))
        assertNull(handler.pendingDeepLinkVerification.value)
        assertEquals(QrScan.NotConnected("NearbyPeer"), handler.qrScan.value)
        handler.scanQR(connectedQr.toUrlString())
        assertEquals(QrScan.NotConnected("NearbyPeer"), handler.qrScan.value)
        verify(meshService, never()).initiateNoiseHandshake(any())

        // clearForPanic wipes pending deep-link prompt, unsent pending challenge, verified fingerprints, and active scanner timer/state.
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "NearbyPeer", noiseKey = noiseKey, isDirectConnection = true)
        )
        assertTrue(handler.requestDeepLinkVerification(connectedQr.toUrlString()))
        val panicPromptId = handler.pendingDeepLinkVerification.value!!.requestId
        handler.clearForPanic()
        assertNull(handler.pendingDeepLinkVerification.value)
        assertFalse(handler.confirmDeepLinkVerification(panicPromptId))

        handler.verifyFingerprintValue(fingerprint)
        handler.scanQR(connectedQr.toUrlString())
        assertEquals(QrScan.Checking("NearbyPeer"), handler.qrScan.value)
        assertTrue(handler.hasUnsentPendingVerifications.value)

        handler.clearForPanic()
        assertNull(handler.qrScan.value)
        assertFalse(handler.hasUnsentPendingVerifications.value)
        assertTrue(handler.verifiedFingerprints.value.isEmpty())
        advanceTimeBy(20_001L)
        assertNull(handler.qrScan.value)
        verify(meshService, never()).sendVerifyChallenge(any(), any(), any())
    }

    @Test
    fun `blocked peer by fingerprint, peer ID, or Nostr key is rejected across deep link, scanQR, handshake, and response`() {
        val peerID = "deadbeef01020304"
        val noiseKey = ByteArray(32) { (it + 31).toByte() }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val nostrPubkeyHex = "55".repeat(32)
        val npub = ContactIdentityResolver.npubFromHex(nostrPubkeyHex)!!
        val qr = createSignedPeerQr(noiseKey = noiseKey, nickname = "SpoofedBlocked", npub = npub)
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

        // Blocked by fingerprint, peer-level Nostr link, or signed QR npub across both entry points.
        assertFalse(handler.requestDeepLinkVerification(qr.toUrlString()))
        handler.scanQR(qr.toUrlString())
        assertNull(handler.qrScan.value)
        blockedFingerprints.clear()
        blockedPeerIds.add(peerID)
        assertFalse(handler.requestDeepLinkVerification(qr.toUrlString()))
        handler.scanQR(qr.toUrlString())
        assertNull(handler.qrScan.value)
        blockedPeerIds.clear()
        blockedNostrPubkeys.add(nostrPubkeyHex)
        assertFalse(handler.requestDeepLinkVerification(qr.toUrlString()))
        handler.scanQR(qr.toUrlString())
        assertNull(handler.qrScan.value)
        verify(meshService, never()).sendVerifyChallenge(any(), any(), any())
        verify(meshService, never()).initiateNoiseHandshake(any())

        // Blocked via Nostr while confirmation dialog is open: confirm fails closed.
        blockedNostrPubkeys.clear()
        assertTrue(handler.requestDeepLinkVerification(qr.toUrlString()))
        val prompt = handler.pendingDeepLinkVerification.value!!
        blockedNostrPubkeys.add(nostrPubkeyHex)
        assertFalse(handler.confirmDeepLinkVerification(prompt.requestId))
        assertNull(handler.pendingDeepLinkVerification.value)
        assertNull(handler.qrScan.value)
        verify(meshService, never()).initiateNoiseHandshake(any())

        // Blocked via Nostr after scanQR while handshake is pending: deferred send drops it.
        blockedNostrPubkeys.clear()
        handler.scanQR(qr.toUrlString())
        assertEquals(QrScan.Checking("BlockedPeer"), handler.qrScan.value)
        assertTrue(handler.hasUnsentPendingVerifications.value)
        blockedNostrPubkeys.add(nostrPubkeyHex)
        handler.sendPendingVerificationIfNeeded(peerID)
        assertFalse(handler.hasUnsentPendingVerifications.value)
        verify(meshService, never()).sendVerifyChallenge(any(), any(), any())

        // Blocked via Nostr while challenge is in flight: valid signed response does not mark verified.
        blockedNostrPubkeys.clear()
        whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Established)
        handler.scanQR(qr.toUrlString())
        val nonceCaptor = argumentCaptor<ByteArray>()
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerID), eq(qr.noiseKeyHex), nonceCaptor.capture())
        blockedNostrPubkeys.add(nostrPubkeyHex)
        val responsePayload = VerificationService.buildVerifyResponse(qr.noiseKeyHex, nonceCaptor.firstValue)!!
        handler.didReceiveVerifyResponse(peerID, responsePayload)
        assertFalse(identityManager.isVerifiedFingerprint(fingerprint))
        assertFalse(handler.verifiedFingerprints.value.contains(fingerprint))
    }

    @Test
    fun `conflicts are rejected until 300s elapsed while late reply succeeds until replaced and old nonce fails after replacement`() {
        val peerID = "0123456789abcdef"
        val noiseKey = ByteArray(32) { (it + 41).toByte() }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val baseSec = 1_700_000_000L
        var wallSec = baseSec
        var monoMs = 1_000L
        val priorQr = createSignedPeerQr(noiseKey = noiseKey, nickname = "PriorPeer", tsSeconds = baseSec)
        val otherSigner = InMemoryEd25519EncryptionService()
        val conflictingNpubQr = createSignedPeerQr(
            noiseKey = noiseKey,
            nickname = "PriorPeer",
            npub = ContactIdentityResolver.npubFromHex("66".repeat(32)),
            tsSeconds = baseSec
        )
        val expiredReplacementQr = createSignedPeerQr(
            noiseKey = noiseKey,
            nickname = "PriorPeer",
            tsSeconds = baseSec - 10L,
            signer = otherSigner
        )
        val freshReplacementQr = createSignedPeerQr(
            noiseKey = noiseKey,
            nickname = "PriorPeer",
            npub = ContactIdentityResolver.npubFromHex("77".repeat(32)),
            tsSeconds = baseSec + 300L
        )

        val meshService = mock<MeshService>()
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "Peer", noiseKey = noiseKey, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(peerID)).thenReturn(fingerprint)
        whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Established)
        state.setConnectedPeers(listOf(peerID))

        val handler = createHandler(meshService, nowSeconds = { wallSec }, elapsedMs = { monoMs })
        handler.scanQR(priorQr.toUrlString())
        val firstNonceCaptor = argumentCaptor<ByteArray>()
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerID), eq(priorQr.noiseKeyHex), firstNonceCaptor.capture())
        val originalNonce = firstNonceCaptor.firstValue

        // Conflicting newly supplied Nostr key rejected at 20,001 ms and 299,999 ms elapsed.
        monoMs = 1_000L + 20_001L
        wallSec = baseSec + 20L
        assertFalse(handler.requestDeepLinkVerification(conflictingNpubQr.toUrlString()))
        assertNull(handler.pendingDeepLinkVerification.value)

        monoMs = 1_000L + 299_999L
        wallSec = baseSec + 299L
        assertFalse(handler.requestDeepLinkVerification(conflictingNpubQr.toUrlString()))
        assertNull(handler.pendingDeepLinkVerification.value)
        verify(meshService, times(1)).sendVerifyChallenge(any(), any(), any())

        // At 300,000 ms elapsed: expired replacement fails closed; valid replacement can be opened and dismissed without deleting original.
        monoMs = 1_000L + 300_000L
        wallSec = baseSec + 300L
        assertFalse(handler.requestDeepLinkVerification(expiredReplacementQr.toUrlString()))
        assertNull(handler.pendingDeepLinkVerification.value)
        assertTrue(handler.requestDeepLinkVerification(freshReplacementQr.toUrlString()))
        handler.dismissDeepLinkVerification(handler.pendingDeepLinkVerification.value!!.requestId)

        // Reaching 300s did not delete the original challenge: its late valid reply still completes.
        val originalReply = VerificationService.buildVerifyResponse(priorQr.noiseKeyHex, originalNonce)!!
        handler.didReceiveVerifyResponse(peerID, originalReply)
        assertTrue(handler.verifiedFingerprints.value.contains(fingerprint))

        // Repeat with a fresh challenge replaced at 300,000 ms: the old nonce cannot complete the replacement.
        handler.unverifyFingerprintValue(fingerprint)
        val secondMesh = mock<MeshService>()
        whenever(secondMesh.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "Peer", noiseKey = noiseKey, isDirectConnection = true)
        )
        whenever(secondMesh.getPeerFingerprint(peerID)).thenReturn(fingerprint)
        whenever(secondMesh.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Established)
        monoMs = 10_000L
        wallSec = baseSec
        val replaceHandler = createHandler(secondMesh, nowSeconds = { wallSec }, elapsedMs = { monoMs })
        replaceHandler.scanQR(priorQr.toUrlString())
        val allNonces = argumentCaptor<ByteArray>()
        verify(secondMesh, times(1)).sendVerifyChallenge(eq(peerID), eq(priorQr.noiseKeyHex), allNonces.capture())
        val oldNonce = allNonces.firstValue

        monoMs = 10_000L + 300_000L
        wallSec = baseSec + 300L
        assertTrue(replaceHandler.requestDeepLinkVerification(freshReplacementQr.toUrlString()))
        assertTrue(replaceHandler.confirmDeepLinkVerification(replaceHandler.pendingDeepLinkVerification.value!!.requestId))
        val replacementNonces = argumentCaptor<ByteArray>()
        verify(secondMesh, times(2)).sendVerifyChallenge(eq(peerID), eq(freshReplacementQr.noiseKeyHex), replacementNonces.capture())

        val staleReply = VerificationService.buildVerifyResponse(priorQr.noiseKeyHex, oldNonce)!!
        replaceHandler.didReceiveVerifyResponse(peerID, staleReply)
        assertFalse(replaceHandler.verifiedFingerprints.value.contains(fingerprint))

        val newReply = VerificationService.buildVerifyResponse(freshReplacementQr.noiseKeyHex, replacementNonces.secondValue)!!
        replaceHandler.didReceiveVerifyResponse(peerID, newReply)
        assertTrue(replaceHandler.verifiedFingerprints.value.contains(fingerprint))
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
        assertTrue(handler.requestDeepLinkVerification(qr.toUrlString()))
        val prompt = handler.pendingDeepLinkVerification.value!!
        assertTrue(prompt.isDirectConnection)

        // Peer falls back from direct nearby link to relayed path before confirmation.
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "NearbyPeer", noiseKey = noiseKey, isDirectConnection = false)
        )
        assertFalse(handler.confirmDeepLinkVerification(prompt.requestId))
        assertNull(handler.pendingDeepLinkVerification.value)
        assertNull(handler.qrScan.value)
        verify(meshService, never()).sendVerifyChallenge(any(), any(), any())
        verify(meshService, never()).initiateNoiseHandshake(any())

        // A fresh prompt reflects the relayed path and succeeds when the path stays unchanged.
        assertTrue(handler.requestDeepLinkVerification(qr.toUrlString()))
        val relayedPrompt = handler.pendingDeepLinkVerification.value!!
        assertFalse(relayedPrompt.isDirectConnection)
        assertTrue(handler.confirmDeepLinkVerification(relayedPrompt.requestId))
        assertEquals(QrScan.Checking("NearbyPeer"), handler.qrScan.value)
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerID), eq(qr.noiseKeyHex), any())
    }

    @Test
    fun `duplicate or conflicting deep links preserve active Checking timeout and late response`() = runTest {
        val peerID = "33445566778899aa"
        val noiseKey = ByteArray(32) { (it + 81).toByte() }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val qr = createSignedPeerQr(noiseKey = noiseKey, nickname = "ActivePeer")
        val conflictingQr = createSignedPeerQr(
            noiseKey = noiseKey,
            nickname = "ActivePeer",
            signer = InMemoryEd25519EncryptionService()
        )

        val meshService = mock<MeshService>()
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "ActivePeer", noiseKey = noiseKey, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(peerID)).thenReturn(fingerprint)
        whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Established)
        state.setConnectedPeers(listOf(peerID))

        val handlerScope = TestScope(UnconfinedTestDispatcher(testScheduler)).backgroundScope
        val handler = createHandler(meshService, handlerScope = handlerScope)

        // Prompt opened before an active check starts: dismissing or confirming it later preserves Checking.
        assertTrue(handler.requestDeepLinkVerification(qr.toUrlString()))
        val preExistingPromptId = handler.pendingDeepLinkVerification.value!!.requestId
        handler.scanQR(qr.toUrlString())
        assertEquals(QrScan.Checking("ActivePeer"), handler.qrScan.value)
        val nonceCaptor = argumentCaptor<ByteArray>()
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerID), eq(qr.noiseKeyHex), nonceCaptor.capture())
        assertFalse(handler.confirmDeepLinkVerification(preExistingPromptId))
        assertEquals(QrScan.Checking("ActivePeer"), handler.qrScan.value)

        // Duplicate, conflicting, and invalid deep links while Checking is active reject before clearing qrScan.
        assertFalse(handler.requestDeepLinkVerification(qr.toUrlString()))
        assertNull(handler.pendingDeepLinkVerification.value)
        assertEquals(QrScan.Checking("ActivePeer"), handler.qrScan.value)
        assertFalse(handler.requestDeepLinkVerification(conflictingQr.toUrlString()))
        assertNull(handler.pendingDeepLinkVerification.value)
        assertEquals(QrScan.Checking("ActivePeer"), handler.qrScan.value)
        handler.dismissDeepLinkVerification()
        assertEquals(QrScan.Checking("ActivePeer"), handler.qrScan.value)
        assertFalse(handler.requestDeepLinkVerification("https://example.com"))
        assertEquals(QrScan.Checking("ActivePeer"), handler.qrScan.value)
        verify(meshService, times(1)).sendVerifyChallenge(any(), any(), any())

        advanceTimeBy(20_001L)
        assertEquals(QrScan.NoAnswer("ActivePeer"), handler.qrScan.value)

        // Conflicting, invalid, and dismissed unrelated deep links after NoAnswer preserve checkedPeerID.
        val otherPeerID = "778899aabbccddee"
        val otherNoiseKey = ByteArray(32) { (it + 111).toByte() }
        val otherFingerprint = ContactIdentityResolver.fingerprintHex(otherNoiseKey)
        val otherQr = createSignedPeerQr(noiseKey = otherNoiseKey, nickname = "OtherPeer")
        whenever(meshService.getPeerInfo(otherPeerID)).thenReturn(
            peerInfo(otherPeerID, nickname = "OtherPeer", noiseKey = otherNoiseKey, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(otherPeerID)).thenReturn(otherFingerprint)
        state.setConnectedPeers(listOf(peerID, otherPeerID))

        assertFalse(handler.requestDeepLinkVerification(conflictingQr.toUrlString()))
        handler.scanQR(conflictingQr.toUrlString())
        assertFalse(handler.requestDeepLinkVerification("https://example.com"))
        assertTrue(handler.requestDeepLinkVerification(otherQr.toUrlString()))
        handler.dismissDeepLinkVerification(handler.pendingDeepLinkVerification.value!!.requestId)
        assertEquals(QrScan.NoAnswer("ActivePeer"), handler.qrScan.value)

        val responsePayload = VerificationService.buildVerifyResponse(qr.noiseKeyHex, nonceCaptor.firstValue)!!
        handler.didReceiveVerifyResponse(peerID, responsePayload)
        assertEquals(QrScan.Verified("ActivePeer"), handler.qrScan.value)
        assertTrue(handler.verifiedFingerprints.value.contains(fingerprint))

        // Peer A reaches NoAnswer -> Peer B opens prompt -> A replies -> B dismissed -> A stays Verified.
        val peerAID = "8899aabbccddeeff"
        val noiseKeyA = ByteArray(32) { (it + 131).toByte() }
        val fpA = ContactIdentityResolver.fingerprintHex(noiseKeyA)
        val qrA = createSignedPeerQr(noiseKey = noiseKeyA, nickname = "PeerA")
        whenever(meshService.getPeerInfo(peerAID)).thenReturn(
            peerInfo(peerAID, nickname = "PeerA", noiseKey = noiseKeyA, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(peerAID)).thenReturn(fpA)
        whenever(meshService.getSessionState(peerAID)).thenReturn(NoiseSession.NoiseSessionState.Established)
        state.setConnectedPeers(listOf(peerAID, otherPeerID))

        handler.scanQR(qrA.toUrlString())
        val captorA = argumentCaptor<ByteArray>()
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerAID), eq(qrA.noiseKeyHex), captorA.capture())
        advanceTimeBy(20_001L)
        assertEquals(QrScan.NoAnswer("PeerA"), handler.qrScan.value)
        assertTrue(handler.requestDeepLinkVerification(otherQr.toUrlString()))
        val promptBId = handler.pendingDeepLinkVerification.value!!.requestId
        handler.didReceiveVerifyResponse(peerAID, VerificationService.buildVerifyResponse(qrA.noiseKeyHex, captorA.firstValue)!!)
        assertEquals(QrScan.Verified("PeerA"), handler.qrScan.value)
        handler.dismissDeepLinkVerification(promptBId)
        assertNull(handler.pendingDeepLinkVerification.value)
        assertEquals(QrScan.Verified("PeerA"), handler.qrScan.value)
    }

    @Test
    fun `rescanning after 10 elapsed seconds with wall clock jumps keeps original deadline and single send`() = runTest {
        val peerID = "66778899aabbccdd"
        val noiseKey = ByteArray(32) { (it + 121).toByte() }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val baseSec = 1_700_000_000L
        val qr = createSignedPeerQr(noiseKey = noiseKey, nickname = "RescanPeer", tsSeconds = baseSec)

        for (wallJumpSec in listOf(60L, -60L)) {
            var wallSec = baseSec
            var monoMs = 5_000L
            val meshService = mock<MeshService>()
            whenever(meshService.getPeerInfo(peerID)).thenReturn(
                peerInfo(peerID, nickname = "RescanPeer", noiseKey = noiseKey, isDirectConnection = true)
            )
            whenever(meshService.getPeerFingerprint(peerID)).thenReturn(fingerprint)
            whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Established)
            state.setConnectedPeers(listOf(peerID))

            val handlerScope = TestScope(UnconfinedTestDispatcher(testScheduler)).backgroundScope
            val handler = createHandler(
                meshService,
                handlerScope = handlerScope,
                nowSeconds = { wallSec },
                elapsedMs = { monoMs }
            )
            handler.scanQR(qr.toUrlString())
            assertEquals(QrScan.Checking("RescanPeer"), handler.qrScan.value)
            val nonceCaptor = argumentCaptor<ByteArray>()
            verify(meshService, times(1)).sendVerifyChallenge(eq(peerID), eq(qr.noiseKeyHex), nonceCaptor.capture())

            advanceTimeBy(4_000L)
            monoMs += 4_000L
            handler.clearQrScan()
            assertNull(handler.qrScan.value)

            // Wall clock jumps +60s or -60s while only 10 monotonic seconds elapsed.
            advanceTimeBy(6_000L)
            monoMs += 6_000L
            wallSec = baseSec + wallJumpSec
            handler.scanQR(qr.toUrlString())
            assertEquals(QrScan.Checking("RescanPeer"), handler.qrScan.value)
            verify(meshService, times(1)).sendVerifyChallenge(any(), any(), any())

            advanceTimeBy(9_999L)
            monoMs += 9_999L
            assertEquals(QrScan.Checking("RescanPeer"), handler.qrScan.value)
            advanceTimeBy(1L)
            runCurrent()
            monoMs += 1L
            assertEquals(QrScan.NoAnswer("RescanPeer"), handler.qrScan.value)

            val responsePayload = VerificationService.buildVerifyResponse(qr.noiseKeyHex, nonceCaptor.firstValue)!!
            handler.didReceiveVerifyResponse(peerID, responsePayload)
            assertEquals(QrScan.Verified("RescanPeer"), handler.qrScan.value)
            verify(meshService, times(1)).sendVerifyChallenge(any(), any(), any())
        }
    }

    @Test
    fun `confirmDeepLinkVerification rechecks QR freshness across 299s, 300s, and 301s with one unchanged URI`() {
        val peerID = "445566778899aabb"
        val noiseKey = ByteArray(32) { (it + 91).toByte() }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val baseSec = 1_700_000_000L
        var wallSec = baseSec + 299L
        val monoMs = 2_000L
        val qr = createSignedPeerQr(
            noiseKey = noiseKey,
            nickname = "BoundaryPeer",
            tsSeconds = baseSec
        )
        val singleUri = qr.toUrlString()

        val meshService = mock<MeshService>()
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "BoundaryPeer", noiseKey = noiseKey, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(peerID)).thenReturn(fingerprint)
        whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Established)
        state.setConnectedPeers(listOf(peerID))

        // Opened at 299s and confirmed at 300s using the unchanged URI: accepted.
        val acceptedHandler = createHandler(meshService, nowSeconds = { wallSec }, elapsedMs = { monoMs })
        assertTrue(acceptedHandler.requestDeepLinkVerification(singleUri))
        val acceptedPromptId = acceptedHandler.pendingDeepLinkVerification.value!!.requestId
        wallSec = baseSec + 300L
        assertTrue(acceptedHandler.confirmDeepLinkVerification(acceptedPromptId))
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerID), eq(qr.noiseKeyHex), any())

        // Opened at 299s and confirmed at 301s using the same unchanged URI: rejected as Expired with 0 sends/handshakes.
        val expiredMesh = mock<MeshService>()
        whenever(expiredMesh.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "BoundaryPeer", noiseKey = noiseKey, isDirectConnection = true)
        )
        whenever(expiredMesh.getPeerFingerprint(peerID)).thenReturn(fingerprint)
        whenever(expiredMesh.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Uninitialized)
        wallSec = baseSec + 299L
        val expiredHandler = createHandler(expiredMesh, nowSeconds = { wallSec }, elapsedMs = { monoMs })
        assertTrue(expiredHandler.requestDeepLinkVerification(singleUri))
        val expiredPromptId = expiredHandler.pendingDeepLinkVerification.value!!.requestId
        wallSec = baseSec + 301L

        assertFalse(expiredHandler.confirmDeepLinkVerification(expiredPromptId))
        assertNull(expiredHandler.pendingDeepLinkVerification.value)
        assertEquals(QrScan.Expired, expiredHandler.qrScan.value)
        verify(expiredMesh, never()).sendVerifyChallenge(any(), any(), any())
        verify(expiredMesh, never()).initiateNoiseHandshake(any())
    }

    @Test
    fun `production Compose gate dismisses route removed before first composition and keeps rotation and replacement`() {
        val mockViewModel = mock<ChatViewModel>()
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        val viewModelDelegateField = MainActivity::class.java.getDeclaredField("chatViewModel\$delegate")
        viewModelDelegateField.isAccessible = true
        viewModelDelegateField.set(activity, lazyOf(mockViewModel))

        val confirmMethod = MainActivity::class.java.getDeclaredMethod(
            "confirmDeepLinkVerificationIfActive",
            AppNavigator::class.java,
            String::class.java
        ).apply { isAccessible = true }

        val firstPrompt = PendingDeepLinkVerification("req-1", "Alice", "ab".repeat(32), true, "bitchat://verify?a=1")
        val replacementPrompt = PendingDeepLinkVerification("req-2", "Bob", "cd".repeat(32), false, "bitchat://verify?b=2")
        val navigator = AppNavigator().apply { initializeIfEmpty(ChatRoute) }
        var pending by mutableStateOf<PendingDeepLinkVerification?>(firstPrompt)
        var rendered: PendingDeepLinkVerification? = null
        var clearCalls = 0
        var showGate by mutableStateOf(true)

        // Route pushed and removed before first composition: gate hides dialog and auto-dismisses.
        navigator.goTo(VerificationRoute(peerID = null))
        navigator.popTo(ChatRoute)
        composeRule.setContent {
            if (showGate) {
                VerificationDeepLinkGate(
                    navigator = navigator,
                    pendingDeepLink = pending,
                    onClearVerification = {
                        clearCalls++
                        pending = null
                    }
                ) { active ->
                    rendered = active
                }
            }
        }
        composeRule.waitForIdle()
        assertNull(rendered)
        assertNull(pending)
        assertEquals(1, clearCalls)

        // Active route keeps dialog rendered across route replacement and simulated rotation remount.
        navigator.goTo(VerificationRoute(peerID = null))
        pending = firstPrompt
        composeRule.waitForIdle()
        assertSame(firstPrompt, rendered)
        assertEquals(1, clearCalls)

        navigator.popTo(ChatRoute)
        navigator.goTo(VerificationRoute(peerID = null))
        pending = replacementPrompt
        composeRule.waitForIdle()
        assertSame(replacementPrompt, rendered)
        assertEquals(1, clearCalls)

        showGate = false
        composeRule.waitForIdle()
        showGate = true
        composeRule.waitForIdle()
        assertSame(replacementPrompt, rendered)
        assertEquals(1, clearCalls)

        // Stale click after route removal dismisses instead of confirming, and gate auto-clears.
        navigator.popTo(ChatRoute)
        confirmMethod.invoke(activity, navigator, "req-2")
        composeRule.waitForIdle()
        assertNull(rendered)
        assertNull(pending)
        assertEquals(2, clearCalls)
        verify(mockViewModel, never()).confirmDeepLinkVerification("req-2")
        verify(mockViewModel).dismissDeepLinkVerification("req-2")
    }

    @Test
    fun `live announced nickname ignores stale peerNicknames and saved contact names across prompt and status cards`() = runTest {
        val peerID = "5566778899aabbcc"
        val noiseKey = ByteArray(32) { (it + 101).toByte() }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val qr = createSignedPeerQr(noiseKey = noiseKey, nickname = "UntrustedQrName")

        state.setPeerNicknames(mapOf(peerID to "StaleMapName"))
        identityManager.cacheFingerprintNickname(fingerprint, "SavedContactName")

        val meshService = mock<MeshService>()
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "  OldLiveName  ", noiseKey = noiseKey, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(peerID)).thenReturn(fingerprint)
        whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Established)
        state.setConnectedPeers(listOf(peerID))

        val handlerScope = TestScope(UnconfinedTestDispatcher(testScheduler)).backgroundScope
        val handler = createHandler(meshService, handlerScope = handlerScope)
        assertTrue(handler.requestDeepLinkVerification(qr.toUrlString()))
        assertEquals("OldLiveName", handler.pendingDeepLinkVerification.value!!.liveNickname)

        // Blank, padded "Unknown", and padded raw peer ID fall back directly to Unknown, never stale/saved names.
        for (invalidLiveName in listOf("   ", "  unknown  ", "  $peerID  ")) {
            whenever(meshService.getPeerInfo(peerID)).thenReturn(
                peerInfo(peerID, nickname = invalidLiveName, noiseKey = noiseKey, isDirectConnection = true)
            )
            assertTrue(handler.requestDeepLinkVerification(qr.toUrlString()))
            assertEquals("Unknown", handler.pendingDeepLinkVerification.value!!.liveNickname)
        }

        // Renaming to a valid live nickname while the prompt is open refreshes Checking, NoAnswer, and Verified.
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "  OldLiveName  ", noiseKey = noiseKey, isDirectConnection = true)
        )
        assertTrue(handler.requestDeepLinkVerification(qr.toUrlString()))
        val prompt = handler.pendingDeepLinkVerification.value!!
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "  NewLiveName  ", noiseKey = noiseKey, isDirectConnection = true)
        )
        assertTrue(handler.confirmDeepLinkVerification(prompt.requestId))
        assertEquals(QrScan.Checking("NewLiveName"), handler.qrScan.value)
        val nonceCaptor = argumentCaptor<ByteArray>()
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerID), eq(qr.noiseKeyHex), nonceCaptor.capture())

        advanceTimeBy(20_001L)
        assertEquals(QrScan.NoAnswer("NewLiveName"), handler.qrScan.value)
        val responsePayload = VerificationService.buildVerifyResponse(qr.noiseKeyHex, nonceCaptor.firstValue)!!
        handler.didReceiveVerifyResponse(peerID, responsePayload)
        assertEquals(QrScan.Verified("NewLiveName"), handler.qrScan.value)
    }

    @Test
    fun `SessionDialogs keys verification dialog by requestId so mid-press replacement does not confirm new peer`() {
        val promptA = PendingDeepLinkVerification("req-a", "Alice", "ab".repeat(32), true, "bitchat://verify?a=1")
        val promptB = PendingDeepLinkVerification("req-b", "Bob", "cd".repeat(32), false, "bitchat://verify?b=2")
        var activePrompt by mutableStateOf<PendingDeepLinkVerification?>(promptA)
        val confirmedIds = mutableListOf<String>()
        val noPassword = MutableStateFlow(false)
        val noChannel = MutableStateFlow<String?>(null)
        val noConsent = MutableStateFlow<LegacyPrivateMediaConsentRequest?>(null)

        composeRule.setContent {
            SessionDialogs(
                showPasswordPrompt = noPassword,
                passwordPromptChannel = noChannel,
                onSubmitChannelPassword = { _, _ -> false },
                onDismissPasswordPrompt = {},
                legacyPrivateMediaConsent = noConsent,
                onApproveLegacyPrivateMedia = {},
                onCancelLegacyPrivateMedia = {},
                pendingDeepLinkVerification = activePrompt,
                onConfirmDeepLinkVerification = { confirmedIds += it },
                onDismissDeepLinkVerification = {},
                showPanicConfirmation = false,
                onConfirmPanic = {},
                onDismissPanicConfirmation = {}
            )
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Verify Alice?").assertIsDisplayed()
        val dialogA = ShadowDialog.getLatestDialog()!!
        val centerA = composeRule.onNodeWithText("Verify").fetchSemanticsNode().boundsInWindow.center
        val downTime = SystemClock.uptimeMillis()
        val downEvent = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, centerA.x, centerA.y, 0)
        dialogA.window!!.decorView.dispatchTouchEvent(downEvent)
        downEvent.recycle()

        activePrompt = promptB
        composeRule.waitForIdle()
        val dialogB = ShadowDialog.getLatestDialog()!!
        assertNotSame(dialogA, dialogB)
        composeRule.onNodeWithText("Verify Bob?").assertIsDisplayed()

        val upTime = downTime + 50L
        val upEventA = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, centerA.x, centerA.y, 0)
        dialogA.window!!.decorView.dispatchTouchEvent(upEventA)
        upEventA.recycle()
        val upEventB = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, centerA.x, centerA.y, 0)
        dialogB.window!!.decorView.dispatchTouchEvent(upEventB)
        upEventB.recycle()
        composeRule.waitForIdle()
        assertTrue(confirmedIds.isEmpty())

        composeRule.onNodeWithText("Verify").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("req-b"), confirmedIds)
    }

    @Test
    fun `reopening active deep link after Back restores Checking with remaining timeout and single send`() = runTest {
        val peerID = "9900aabbccddeeff"
        val noiseKey = ByteArray(32) { (it + 141).toByte() }
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val baseSec = 1_700_000_000L
        var wallSec = baseSec
        var monoMs = 1_000L
        val qr = createSignedPeerQr(noiseKey = noiseKey, nickname = "ReopenPeer", tsSeconds = baseSec)

        val meshService = mock<MeshService>()
        whenever(meshService.getPeerInfo(peerID)).thenReturn(
            peerInfo(peerID, nickname = "ReopenPeer", noiseKey = noiseKey, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(peerID)).thenReturn(fingerprint)
        whenever(meshService.getSessionState(peerID)).thenReturn(NoiseSession.NoiseSessionState.Established)
        state.setConnectedPeers(listOf(peerID))

        val handlerScope = TestScope(UnconfinedTestDispatcher(testScheduler)).backgroundScope
        val handler = createHandler(
            meshService,
            handlerScope = handlerScope,
            nowSeconds = { wallSec },
            elapsedMs = { monoMs }
        )

        assertTrue(handler.requestDeepLinkVerification(qr.toUrlString()))
        assertTrue(handler.confirmDeepLinkVerification(handler.pendingDeepLinkVerification.value!!.requestId))
        assertEquals(QrScan.Checking("ReopenPeer"), handler.qrScan.value)
        val nonceCaptor = argumentCaptor<ByteArray>()
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerID), eq(qr.noiseKeyHex), nonceCaptor.capture())

        // User presses Back (route disposal clears qrScan/checkedPeerID) and reopens the same link at 10s.
        advanceTimeBy(4_000L)
        monoMs += 4_000L
        handler.clearQrScan()
        assertNull(handler.qrScan.value)

        advanceTimeBy(6_000L)
        monoMs += 6_000L
        wallSec = baseSec + 10L
        assertFalse(handler.requestDeepLinkVerification(qr.toUrlString()))
        assertNull(handler.pendingDeepLinkVerification.value)
        assertEquals(QrScan.Checking("ReopenPeer"), handler.qrScan.value)
        verify(meshService, times(1)).sendVerifyChallenge(any(), any(), any())
        verify(meshService, never()).initiateNoiseHandshake(any())

        advanceTimeBy(9_999L)
        monoMs += 9_999L
        assertEquals(QrScan.Checking("ReopenPeer"), handler.qrScan.value)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(QrScan.NoAnswer("ReopenPeer"), handler.qrScan.value)

        val reply = VerificationService.buildVerifyResponse(qr.noiseKeyHex, nonceCaptor.firstValue)!!
        handler.didReceiveVerifyResponse(peerID, reply)
        assertEquals(QrScan.Verified("ReopenPeer"), handler.qrScan.value)
        verify(meshService, times(1)).sendVerifyChallenge(any(), any(), any())
    }

    @Test
    fun `discarded challenge clears matching displayed check and timer while preserving unrelated check`() = runTest {
        val peerA = "aa11bb22cc33dd44"
        val noiseKeyA = ByteArray(32) { (it + 151).toByte() }
        val fpA = ContactIdentityResolver.fingerprintHex(noiseKeyA)
        val qrA = createSignedPeerQr(noiseKey = noiseKeyA, nickname = "PeerA")

        val peerB = "bb22cc33dd44ee55"
        val noiseKeyB = ByteArray(32) { (it + 161).toByte() }
        val fpB = ContactIdentityResolver.fingerprintHex(noiseKeyB)
        val qrB = createSignedPeerQr(noiseKey = noiseKeyB, nickname = "PeerB")

        val blockedFingerprints = mutableSetOf<String>()
        val meshService = mock<MeshService>()
        whenever(meshService.getPeerInfo(peerA)).thenReturn(
            peerInfo(peerA, nickname = "PeerA", noiseKey = noiseKeyA, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(peerA)).thenReturn(fpA)
        whenever(meshService.getSessionState(peerA)).thenReturn(NoiseSession.NoiseSessionState.Uninitialized)
        whenever(meshService.getPeerInfo(peerB)).thenReturn(
            peerInfo(peerB, nickname = "PeerB", noiseKey = noiseKeyB, isDirectConnection = true)
        )
        whenever(meshService.getPeerFingerprint(peerB)).thenReturn(fpB)
        whenever(meshService.getSessionState(peerB)).thenReturn(NoiseSession.NoiseSessionState.Established)
        state.setConnectedPeers(listOf(peerA, peerB))

        val handlerScope = TestScope(UnconfinedTestDispatcher(testScheduler)).backgroundScope
        val handler = createHandler(
            meshService,
            blockedFingerprints = blockedFingerprints,
            handlerScope = handlerScope
        )

        // Matching deferred-send discard clears displayed Checking and cancels its 20s timer.
        handler.scanQR(qrA.toUrlString())
        assertEquals(QrScan.Checking("PeerA"), handler.qrScan.value)
        blockedFingerprints.add(fpA)
        handler.sendPendingVerificationIfNeeded(peerA)
        assertNull(handler.qrScan.value)
        assertFalse(handler.hasUnsentPendingVerifications.value)
        advanceTimeBy(20_001L)
        assertNull(handler.qrScan.value)

        // Matching missing-fingerprint response discard clears displayed NoAnswer.
        blockedFingerprints.clear()
        whenever(meshService.getSessionState(peerA)).thenReturn(NoiseSession.NoiseSessionState.Established)
        handler.scanQR(qrA.toUrlString())
        val captorA = argumentCaptor<ByteArray>()
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerA), eq(qrA.noiseKeyHex), captorA.capture())
        advanceTimeBy(20_001L)
        assertEquals(QrScan.NoAnswer("PeerA"), handler.qrScan.value)
        whenever(meshService.getPeerFingerprint(peerA)).thenReturn(null)
        handler.didReceiveVerifyResponse(peerA, VerificationService.buildVerifyResponse(qrA.noiseKeyHex, captorA.firstValue)!!)
        assertNull(handler.qrScan.value)

        // Discarding peer A while peer B is displayed leaves peer B's check, timer, and late Verified intact.
        whenever(meshService.getSessionState(peerA)).thenReturn(NoiseSession.NoiseSessionState.Uninitialized)
        whenever(meshService.getPeerFingerprint(peerA)).thenReturn(fpA)
        handler.scanQR(qrA.toUrlString())
        handler.scanQR(qrB.toUrlString())
        assertEquals(QrScan.Checking("PeerB"), handler.qrScan.value)
        val captorB = argumentCaptor<ByteArray>()
        verify(meshService, times(1)).sendVerifyChallenge(eq(peerB), eq(qrB.noiseKeyHex), captorB.capture())

        blockedFingerprints.add(fpA)
        handler.sendPendingVerificationIfNeeded(peerA)
        assertEquals(QrScan.Checking("PeerB"), handler.qrScan.value)
        advanceTimeBy(20_001L)
        assertEquals(QrScan.NoAnswer("PeerB"), handler.qrScan.value)
        handler.didReceiveVerifyResponse(peerB, VerificationService.buildVerifyResponse(qrB.noiseKeyHex, captorB.firstValue)!!)
        assertEquals(QrScan.Verified("PeerB"), handler.qrScan.value)
    }
}
