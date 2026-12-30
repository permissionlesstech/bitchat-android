package com.bitchat.android.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.*
import com.bitchat.android.noise.NoiseSession.NoiseSessionState
import com.bitchat.android.services.*
import com.bitchat.android.util.hexEncodedString
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class VerificationDeepLinkConfirmationTest {
    private val appContext: Context = ApplicationProvider.getApplicationContext()
    private val context: Context = object : ContextWrapper(appContext) {
        private val english by lazy { EnglishResources(appContext.resources) }
        override fun getResources(): Resources = english
    }
    private lateinit var signer: EncryptionService

    @Before
    fun setUp() {
        signer = EncryptionService(appContext)
        VerificationService.configure(signer)
    }

    private fun key(seed: Int) = ByteArray(32) { (it + seed).toByte() }
    private fun peer(id: String, nick: String, k: ByteArray, connected: Boolean = true, direct: Boolean = true) =
        PeerInfo(id, nick, connected, direct, k.copyOf(), null, false, 1_700_000_000_000L)
    private fun reply(qr: VerificationService.VerificationQR, nonce: ByteArray) =
        VerificationService.buildVerifyResponse(qr.noiseKeyHex, nonce)!!

    private fun signedQr(k: ByteArray, nick: String = "Spoofed", npub: String? = null, ts: Long = System.currentTimeMillis() / 1000L) =
        VerificationService.VerificationQR(
            1, k.hexEncodedString(), signer.getSigningPublicKey()!!.hexEncodedString(),
            npub, nick, ts, "AAAAAAAAAAAAAAAAAAAAAA", ""
        ).let { it.copy(sigHex = signer.signData(it.canonicalBytes())!!.hexEncodedString()) }

    private fun TestScope.setup(
        id: String,
        k: ByteArray,
        nick: String,
        direct: Boolean = true,
        blockedFp: Set<String> = emptySet(),
        blockedPeer: Set<String> = emptySet(),
        blockedNostr: Set<String> = emptySet(),
        nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
        elapsedMs: () -> Long = { 1_000L }
    ): Pair<Pair<VerificationHandler, ChatState>, Pair<MeshService, SecureIdentityStateManager>> {
        val mesh = mock<MeshService>()
        val fp = ContactIdentityResolver.fingerprintHex(k)
        whenever(mesh.getPeerInfo(id)).thenReturn(peer(id, nick, k, direct = direct))
        whenever(mesh.getPeerFingerprint(id)).thenReturn(fp)
        whenever(mesh.getSessionState(id)).thenReturn(NoiseSessionState.Established)
        val scope = TestScope(UnconfinedTestDispatcher(testScheduler)).backgroundScope
        val state = ChatState(scope).apply {
            setConnectedPeers(listOf(id))
            setPeerNicknames(mapOf(id to "StaleMapName"))
        }
        val identity = SecureIdentityStateManager(
            appContext.getSharedPreferences("verify-dl-${UUID.randomUUID()}", Context.MODE_PRIVATE),
            testOnly = true
        )
        val h = VerificationHandler(
            context, scope, { mesh }, identity, state, mock(), MessageManager(state),
            { f -> blockedFp.any { it.equals(f, ignoreCase = true) } },
            { it in blockedPeer },
            { hex -> blockedNostr.any { it.equals(hex, ignoreCase = true) } },
            nowSeconds = nowSeconds, elapsedMs = elapsedMs
        )
        return (h to state) to (mesh to identity)
    }

    @Test
    fun `deep link waits for confirmation keeps URI private uses live name and clears on panic`() = runTest {
        val (id, k) = "1122334455667788" to key(11)
        val (idB, kB) = "aabbccddeeff0011" to key(77)
        val fp = ContactIdentityResolver.fingerprintHex(k)
        var monoMs = 1_000L
        val (hs, mi) = setup(id, k, "  LivePeer  ", direct = false, elapsedMs = { monoMs })
        val (h, state) = hs
        val (mesh, identity) = mi
        val qr = signedQr(k)
        val qrB = signedQr(kB, nick = "PeerB")
        whenever(mesh.getPeerInfo(idB)).thenReturn(peer(idB, "PeerB", kB))
        whenever(mesh.getPeerFingerprint(idB)).thenReturn(ContactIdentityResolver.fingerprintHex(kB))
        state.setConnectedPeers(listOf(id, idB))

        assertTrue(h.requestDeepLinkVerification(qr.toUrlString()))
        val prompt = h.pendingDeepLinkVerification.value!!
        assertEquals("LivePeer", prompt.liveNickname)
        assertEquals(fp, prompt.fingerprint)
        assertFalse(prompt.isDirectConnection)
        assertFalse(prompt.toString().contains("bitchat://verify"))
        assertNull(identity.getCachedFingerprintNickname(fp))
        verify(mesh, never()).sendVerifyChallenge(any(), any(), any())
        verify(mesh, never()).initiateNoiseHandshake(any())

        for (bad in listOf("  ", " unknown ", " $id ")) {
            whenever(mesh.getPeerInfo(id)).thenReturn(peer(id, bad, k, direct = false))
            assertTrue(h.requestDeepLinkVerification(qr.toUrlString()))
            assertEquals("Unknown", h.pendingDeepLinkVerification.value!!.liveNickname)
        }
        whenever(mesh.getPeerInfo(id)).thenReturn(peer(id, "LivePeer", k, direct = false))
        assertTrue(h.requestDeepLinkVerification(qr.toUrlString()))
        val confirmId = h.pendingDeepLinkVerification.value!!.requestId

        assertTrue(h.confirmDeepLinkVerification(confirmId))
        assertFalse(h.confirmDeepLinkVerification(confirmId))
        assertEquals(QrScan.Checking("LivePeer"), h.qrScan.value)
        assertNull(identity.getCachedFingerprintNickname(fp))
        val nonce = argumentCaptor<ByteArray>().also {
            verify(mesh, times(1)).sendVerifyChallenge(eq(id), eq(qr.noiseKeyHex), it.capture())
        }.firstValue
        // Back -> reopen A at 10s -> open & cancel B -> A keeps Checking and times out at original 20s mark.
        monoMs += 10_000L
        assertFalse(h.requestDeepLinkVerification(qr.toUrlString()))
        assertNull(h.pendingDeepLinkVerification.value)
        h.clearQrScan()
        assertNull(h.qrScan.value)
        assertFalse(h.requestDeepLinkVerification(qr.toUrlString()))
        assertEquals(QrScan.Checking("LivePeer"), h.qrScan.value)
        assertTrue(h.requestDeepLinkVerification(qrB.toUrlString()))
        val promptB = h.pendingDeepLinkVerification.value!!.requestId
        assertEquals(QrScan.Checking("LivePeer"), h.qrScan.value)
        h.dismissDeepLinkVerification(promptB)
        assertNull(h.pendingDeepLinkVerification.value)
        assertEquals(QrScan.Checking("LivePeer"), h.qrScan.value)
        verify(mesh, times(1)).sendVerifyChallenge(eq(id), eq(qr.noiseKeyHex), any())

        advanceTimeBy(10_001L)
        assertEquals(QrScan.NoAnswer("LivePeer"), h.qrScan.value)
        h.didReceiveVerifyResponse(id, reply(qr, nonce))
        assertEquals(QrScan.Verified("LivePeer"), h.qrScan.value)
        assertTrue(fp in h.verifiedFingerprints.value)

        whenever(mesh.getSessionState(id)).thenReturn(NoiseSessionState.Uninitialized)
        monoMs += 20_000L
        assertTrue(h.requestDeepLinkVerification(qr.toUrlString()))
        val panicId = h.pendingDeepLinkVerification.value!!.requestId
        h.clearForPanic()
        assertNull(h.pendingDeepLinkVerification.value)
        assertFalse(h.confirmDeepLinkVerification(panicId))
        assertTrue(h.verifiedFingerprints.value.isEmpty())
        h.scanQR(qr.toUrlString())
        assertTrue(h.hasUnsentPendingVerifications.value)
        h.clearForPanic()
        assertNull(h.qrScan.value)
        assertFalse(h.hasUnsentPendingVerifications.value)
        advanceTimeBy(20_001L)
        assertNull(h.qrScan.value)
    }

    @Test
    fun `rejected expired blocked mismatched and path-changed requests give explicit feedback`() = runTest {
        val (id, k, nostrHex) = Triple("2233445566778899", key(21), "55".repeat(32))
        val fp = ContactIdentityResolver.fingerprintHex(k)
        val baseSec = 1_700_000_000L
        var wallSec = baseSec
        var monoMs = 1_000L
        val (blockedFp, blockedPeer, blockedNostr) = Triple(mutableSetOf<String>(), mutableSetOf<String>(), mutableSetOf<String>())
        val (hs, mi) = setup(id, k, "Peer", blockedFp = blockedFp, blockedPeer = blockedPeer, blockedNostr = blockedNostr, nowSeconds = { wallSec }, elapsedMs = { monoMs })
        val h = hs.first
        val mesh = mi.first
        whenever(mesh.getStaticNoisePublicKey()).thenReturn(key(99))
        val qr = signedQr(k, "Spoofed", ContactIdentityResolver.npubFromHex(nostrHex), baseSec)

        assertFalse(h.requestDeepLinkVerification("https://example.com"))
        assertEquals(QrScan.NotACode, h.qrScan.value)
        assertFalse(h.requestDeepLinkVerification(signedQr(k, ts = baseSec - 3_600L).toUrlString()))
        assertEquals(QrScan.Expired, h.qrScan.value)
        assertFalse(h.requestDeepLinkVerification(signedQr(key(99), ts = baseSec).toUrlString()))
        assertEquals(QrScan.OwnCode, h.qrScan.value)
        whenever(mesh.getPeerInfo(id)).thenReturn(peer(id, "Peer", k, connected = false))
        assertFalse(h.requestDeepLinkVerification(qr.toUrlString()))
        assertEquals(QrScan.NotConnected("Spoofed"), h.qrScan.value)
        whenever(mesh.getPeerInfo(id)).thenReturn(peer(id, "Peer", k, connected = true))

        h.scanQR(qr.toUrlString())
        val firstNonce = argumentCaptor<ByteArray>().also {
            verify(mesh, times(1)).sendVerifyChallenge(eq(id), eq(qr.noiseKeyHex), it.capture())
        }.firstValue
        assertFalse(h.requestDeepLinkVerification("https://example.com"))
        assertEquals(QrScan.Checking("Peer"), h.qrScan.value)
        advanceTimeBy(20_001L)
        monoMs += 20_001L
        assertEquals(QrScan.NoAnswer("Peer"), h.qrScan.value)
        assertFalse(h.requestDeepLinkVerification("https://example.com"))
        assertEquals(QrScan.NotACode, h.qrScan.value)

        for ((target, value) in listOf(blockedFp to fp, blockedPeer to id, blockedNostr to nostrHex)) {
            target.add(value)
            assertFalse(h.requestDeepLinkVerification(qr.toUrlString()))
            assertEquals(QrScan.Blocked, h.qrScan.value)
            h.scanQR(qr.toUrlString())
            assertEquals(QrScan.Blocked, h.qrScan.value)
            target.clear()
        }

        wallSec = baseSec + 299L
        assertTrue(h.requestDeepLinkVerification(qr.toUrlString()))
        val pathFlipId = h.pendingDeepLinkVerification.value!!.requestId
        whenever(mesh.getPeerInfo(id)).thenReturn(peer(id, "Peer", k, direct = false))
        assertFalse(h.confirmDeepLinkVerification(pathFlipId))
        val replacement = h.pendingDeepLinkVerification.value!!
        assertFalse(replacement.isDirectConnection)
        assertNotEquals(pathFlipId, replacement.requestId)
        wallSec = baseSec + 301L
        assertFalse(h.confirmDeepLinkVerification(replacement.requestId))
        assertEquals(QrScan.Expired, h.qrScan.value)

        wallSec = baseSec + 300L
        whenever(mesh.getSessionState(id)).thenReturn(NoiseSessionState.Uninitialized)
        assertTrue(h.requestDeepLinkVerification(qr.toUrlString()))
        assertTrue(h.confirmDeepLinkVerification(h.pendingDeepLinkVerification.value!!.requestId))
        blockedNostr.add(nostrHex)
        h.sendPendingVerificationIfNeeded(id)
        assertEquals(QrScan.Blocked, h.qrScan.value)
        assertFalse(h.hasUnsentPendingVerifications.value)
        verify(mesh, times(1)).sendVerifyChallenge(any(), any(), any())

        blockedNostr.clear()
        whenever(mesh.getSessionState(id)).thenReturn(NoiseSessionState.Established)
        h.scanQR(qr.toUrlString())
        val nonce = argumentCaptor<ByteArray>().also {
            verify(mesh, times(2)).sendVerifyChallenge(eq(id), eq(qr.noiseKeyHex), it.capture())
        }.secondValue
        h.didReceiveVerifyResponse(id, reply(qr, firstNonce))
        assertFalse(fp in h.verifiedFingerprints.value)
        assertEquals(QrScan.Checking("Peer"), h.qrScan.value)
        whenever(mesh.getPeerFingerprint(id)).thenReturn("00".repeat(32))
        h.didReceiveVerifyResponse(id, reply(qr, nonce))
        assertFalse(fp in h.verifiedFingerprints.value)
        assertNull(h.qrScan.value)
    }
}
