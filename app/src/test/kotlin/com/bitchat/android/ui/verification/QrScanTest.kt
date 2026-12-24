package com.bitchat.android.ui.verification

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.chat.QrScan
import com.bitchat.android.chat.VerificationHandler
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.PeerInfo
import com.bitchat.android.noise.NoiseSession
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.services.FavoritesAccess
import com.bitchat.android.identity.VerificationService
import com.bitchat.android.util.hexEncodedString
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner

/** What the scanner says about a code, from the scan to the other phone's answer. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class QrScanTest {
    // Unit tests run without the app's strings.
    private val context: Context = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
        override fun getResources(): Resources = mock(defaultAnswer = { if (it.method.returnType == String::class.java) "" else null })
    }
    private val peerID = "a1b2c3d4e5f60708"
    private val fingerprint = "ab".repeat(32)
    private val mesh = mock<MeshService>()

    /** Signs both the code and the answer: the phone being scanned. */
    private lateinit var adasPhone: EncryptionService
    private lateinit var adasKey: ByteArray

    @Before
    fun setUp() {
        adasPhone = EncryptionService(context)
        VerificationService.configure(adasPhone)
        adasKey = adasPhone.getStaticPublicKey()!!
        whenever(mesh.getStaticNoisePublicKey()) doReturn ByteArray(32) { 7 }
        whenever(mesh.getPeerFingerprint(peerID)) doReturn fingerprint
        whenever(mesh.getSessionState(peerID)) doReturn NoiseSession.NoiseSessionState.Established
        whenever(mesh.getPeerInfo(peerID)) doReturn PeerInfo(
            id = peerID, nickname = "ada", isConnected = true, isDirectConnection = true,
            noisePublicKey = adasKey, signingPublicKey = null, isVerifiedNickname = true, lastSeen = 0
        )
    }

    private fun TestScope.scanner(connected: Boolean = true): VerificationHandler {
        val scope = TestScope(UnconfinedTestDispatcher(testScheduler)).backgroundScope
        val state = ChatState(scope, AppStateStore)
        if (connected) state.setConnectedPeers(listOf(peerID))
        val prefs = context.getSharedPreferences("qr-scan-test", Context.MODE_PRIVATE)
        return VerificationHandler(
            context = context,
            scope = scope,
            getMeshService = { mesh },
            identityManager = SecureIdentityStateManager(prefs, testOnly = true),
            state = state,
            notificationManager = mock<NotificationManager>(),
            messageManager = MessageManager(state, AppStateStore),
            favoritesAccess = FavoritesAccess(context),
            appStateStore = AppStateStore
        )
    }

    private fun adasCode(secondsAgo: Long = 0): String {
        val code = VerificationService.VerificationQR(
            v = 1,
            noiseKeyHex = adasKey.hexEncodedString(),
            signKeyHex = adasPhone.getSigningPublicKey()!!.hexEncodedString(),
            npub = null,
            nickname = "ada",
            ts = System.currentTimeMillis() / 1000 - secondsAgo,
            nonceB64 = "AAAAAAAAAAAAAAAAAAAAAA",
            sigHex = ""
        )
        return code.copy(sigHex = adasPhone.signData(code.canonicalBytes())!!.hexEncodedString()).toUrlString()
    }

    private fun askedNonce(): ByteArray = argumentCaptor<ByteArray>().run {
        verify(mesh).sendVerifyChallenge(eq(peerID), any(), capture())
        firstValue
    }

    private fun answerTo(nonce: ByteArray) =
        VerificationService.buildVerifyResponse(adasKey.hexEncodedString(), nonce)!!

    @Test
    fun `a code that cannot be used says why and asks nobody`() = runTest {
        val scanner = scanner()

        scanner.scanQR("https://example.com")
        assertEquals(QrScan.NotACode, scanner.qrScan.value)
        scanner.scanQR(adasCode(secondsAgo = 3_600))
        assertEquals(QrScan.Expired, scanner.qrScan.value)
        whenever(mesh.getStaticNoisePublicKey()) doReturn adasKey
        scanner.scanQR(adasCode())
        assertEquals(QrScan.OwnCode, scanner.qrScan.value)

        verify(mesh, never()).sendVerifyChallenge(any(), any(), any())
    }

    @Test
    fun `somebody who is not around is named`() = runTest {
        val scanner = scanner(connected = false)
        scanner.scanQR(adasCode())
        assertEquals(QrScan.NotConnected("ada"), scanner.qrScan.value)
    }

    @Test
    fun `only the right answer verifies`() = runTest {
        val scanner = scanner()
        scanner.scanQR(adasCode())
        assertEquals(QrScan.Checking("ada"), scanner.qrScan.value)

        scanner.didReceiveVerifyResponse(peerID, answerTo(ByteArray(16)))
        assertEquals(QrScan.Checking("ada"), scanner.qrScan.value)
        assertFalse(fingerprint in scanner.verifiedFingerprints.value)

        scanner.didReceiveVerifyResponse(peerID, answerTo(askedNonce()))
        assertEquals(QrScan.Verified("ada"), scanner.qrScan.value)
        assertTrue(fingerprint in scanner.verifiedFingerprints.value)
    }

    @Test
    fun `no answer is said after a while, and a late one still counts`() = runTest {
        val scanner = scanner()
        scanner.scanQR(adasCode())
        advanceTimeBy(20_001)
        assertEquals(QrScan.NoAnswer("ada"), scanner.qrScan.value)

        scanner.didReceiveVerifyResponse(peerID, answerTo(askedNonce()))
        assertEquals(QrScan.Verified("ada"), scanner.qrScan.value)
    }

    @Test
    fun `closing the scanner forgets the result but not the question`() = runTest {
        val scanner = scanner()
        scanner.scanQR(adasCode())
        scanner.clearQrScan()
        advanceTimeBy(20_001)
        assertNull(scanner.qrScan.value)

        scanner.didReceiveVerifyResponse(peerID, answerTo(askedNonce()))
        assertNull(scanner.qrScan.value)
        assertTrue(fingerprint in scanner.verifiedFingerprints.value)
    }

    @Test
    fun `a code held in front of the camera counts once, then again after a pause`() {
        val repeats = ScanRepeats()
        assertTrue(repeats.isNews("a", 0))
        assertFalse(repeats.isNews("a", 1_000))
        assertTrue(repeats.isNews("b", 1_100))
        assertTrue(repeats.isNews("a", 1_200))
        assertTrue(repeats.isNews("a", 60_000))
    }
}
