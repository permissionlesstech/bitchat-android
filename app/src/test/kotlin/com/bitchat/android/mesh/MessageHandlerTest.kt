package com.bitchat.android.mesh

import android.os.Build
import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.NoisePayload
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.noise.NoisePeerIdentity
import com.bitchat.android.noise.AuthenticatedNoiseSession
import com.bitchat.android.noise.NoiseDecryptionResult
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.services.meshgraph.MeshGraphService
import com.bitchat.android.util.AppConstants
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class MessageHandlerTest {
    private lateinit var handler: MessageHandler
    private lateinit var delegate: MessageHandlerDelegate

    private val myPeerID = "1111222233334444"
    private val noiseKey = ByteArray(32) { 0x0B }
    private val peerID = NoisePeerIdentity.derivePeerID(noiseKey)!!
    private val authenticatedSession = AuthenticatedNoiseSession(
        noiseKey,
        ByteArray(32) { 0x5D }
    )
    private val nickname = "peer"
    private val signingKey = ByteArray(32) { 0x0A }
    private val signature = ByteArray(64) { 1 }
    private val announceClockSkewToleranceMs = 10 * 60 * 1000L

    @Before
    fun setup() {
        MeshGraphService.resetForTesting()
        handler = MessageHandler(myPeerID, RuntimeEnvironment.getApplication())
        delegate = mock()
        handler.delegate = delegate

        whenever(delegate.getPeerInfo(peerID)).thenReturn(null)
        whenever(delegate.verifyEd25519Signature(any(), any(), any())).thenReturn(true)
        whenever(delegate.isPrivateMediaPinned(any())).thenReturn(false)
        whenever(
            delegate.updatePeerInfoFromVerifiedAnnouncement(
                any(), any(), any(), any(), any(), anyOrNull(), anyOrNull(), any()
            )
        ).thenReturn(true)
    }

    @After
    fun tearDown() {
        MeshBridgeTraffic.handler = null
        MeshGraphService.resetForTesting()
    }

    @Test
    fun `handleAnnounce accepts announce within clock skew tolerance for identity binding`() {
        runBlocking {
            val packet = announcePacket(ageMs = AppConstants.Mesh.STALE_PEER_TIMEOUT_MS + 1_000)

            val result = handler.handleAnnounce(RoutedPacket(packet, peerID, "direct-link"))

            assertTrue("Announce within clock skew tolerance should still store peer identity", result)
            verify(delegate).updatePeerInfoFromVerifiedAnnouncement(
                eq(peerID), eq(nickname), any(), any(), eq(true), anyOrNull(), anyOrNull(), any()
            )
        }
    }

    @Test
    fun `handleAnnounce accepts future announce within clock skew tolerance`() {
        runBlocking {
            val packet = announcePacket(ageMs = -(AppConstants.Mesh.STALE_PEER_TIMEOUT_MS + 1_000))

            val result = handler.handleAnnounce(RoutedPacket(packet, peerID, "direct-link"))

            assertTrue("Future announce within clock skew tolerance should still store peer identity", result)
            verify(delegate).updatePeerInfoFromVerifiedAnnouncement(
                eq(peerID), eq(nickname), any(), any(), eq(true), anyOrNull(), anyOrNull(), any()
            )
        }
    }

    @Test
    fun `handleAnnounce stores advertised capabilities including unknown bits`() {
        runBlocking {
            val capabilities = PeerCapabilities(
                PeerCapabilities.PRIVATE_MEDIA.rawValue or (1L shl 15)
            )
            val packet = announcePacket(ageMs = 0, capabilities = capabilities)

            val result = handler.handleAnnounce(RoutedPacket(packet, peerID, "direct-link"))

            assertTrue(result)
            verify(delegate).updatePeerInfoFromVerifiedAnnouncement(
                eq(peerID),
                eq(nickname),
                any(),
                any(),
                eq(true),
                eq(capabilities),
                anyOrNull(),
                eq(packet.timestamp.toLong())
            )
        }
    }

    @Test
    fun `handleAnnounce names a peer that announced nothing to see after its ID`() {
        runBlocking {
            for (blank in listOf("", "   ", "\u200B")) {
                val packet = announcePacket(ageMs = 0, nickname = blank)
                assertTrue(handler.handleAnnounce(RoutedPacket(packet, peerID, "direct-link")))
            }

            verify(delegate, times(3)).updatePeerInfoFromVerifiedAnnouncement(
                eq(peerID), eq("anon${peerID.take(4)}"), any(), any(), eq(true),
                anyOrNull(), anyOrNull(), any()
            )
        }
    }

    @Test
    fun `handleAnnounce rejects announce older than clock skew tolerance`() {
        runBlocking {
            val packet = announcePacket(ageMs = announceClockSkewToleranceMs + 1_000)

            val result = handler.handleAnnounce(RoutedPacket(packet, peerID, "relay-link"))

            assertFalse("Announce older than clock skew tolerance should not store peer identity", result)
            verify(delegate, never()).updatePeerInfoFromVerifiedAnnouncement(
                any(), any(), any(), any(), any(), anyOrNull(), anyOrNull(), any()
            )
        }
    }

    @Test
    fun `handleAnnounce never promotes capability after invalid signature`() {
        runBlocking {
            whenever(delegate.verifyEd25519Signature(any(), any(), any())).thenReturn(false)
            val packet = announcePacket(ageMs = 0, capabilities = PeerCapabilities.PRIVATE_MEDIA)

            val result = handler.handleAnnounce(RoutedPacket(packet, peerID, "direct-link"))

            assertFalse(result)
            verify(delegate, never()).updatePeerInfoFromVerifiedAnnouncement(
                any(), any(), any(), any(), any(), anyOrNull(), anyOrNull(), any()
            )
        }
    }

    @Test
    fun `directed raw private media requires a valid signature`() {
        runBlocking {
            val nowMs = 1_700_000_000_000L
            handler.clockMs = { nowMs }
            whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
            whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
            whenever(delegate.getPeerNickname(peerID)).thenReturn(nickname)
            whenever(delegate.isPrivateMediaPinned(noiseKey)).thenReturn(false)
            whenever(delegate.verifySignature(any(), eq(peerID))).thenReturn(false)
            val file = BitchatFilePacket(
                fileName = "legacy.jpg",
                fileSize = 3,
                mimeType = "image/jpeg",
                content = byteArrayOf(1, 2, 3)
            )
            val unsigned = BitchatPacket(
                version = 2u,
                type = MessageType.FILE_TRANSFER.value,
                senderID = peerID.hexToBytes(),
                recipientID = myPeerID.hexToBytes(),
                timestamp = nowMs.toULong(),
                payload = file.encode()!!,
                signature = null,
                ttl = 7u
            )

            assertFalse(handler.handleMessage(RoutedPacket(unsigned, peerID, "direct-link")))
            assertFalse(
                handler.handleMessage(
                    RoutedPacket(unsigned.copy(signature = ByteArray(64) { 1 }), peerID, "direct-link")
                )
            )

            verify(delegate, never()).onMessageReceived(any())
        }
    }

    @Test
    fun `valid signed directed raw private media remains interoperable`() {
        runBlocking {
            val nowMs = 1_700_000_000_000L
            handler.clockMs = { nowMs }
            whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
            whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
            whenever(delegate.getPeerNickname(peerID)).thenReturn(nickname)
            whenever(delegate.verifySignature(any(), eq(peerID))).thenReturn(true)
            whenever(delegate.isPrivateMediaPinned(noiseKey)).thenReturn(false)
            val file = BitchatFilePacket(
                fileName = "legacy-valid.jpg",
                fileSize = 3,
                mimeType = "image/jpeg",
                content = byteArrayOf(1, 2, 3)
            )
            val packet = BitchatPacket(
                version = 2u,
                type = MessageType.FILE_TRANSFER.value,
                senderID = peerID.hexToBytes(),
                recipientID = myPeerID.hexToBytes(),
                timestamp = nowMs.toULong(),
                payload = file.encode()!!,
                signature = signature,
                ttl = 7u
            )

            assertTrue(handler.handleMessage(RoutedPacket(packet, peerID, "direct-link")))

            verify(delegate).verifySignature(packet, peerID)
            verify(delegate).isPrivateMediaPinned(noiseKey)
            val captor = argumentCaptor<com.bitchat.android.model.BitchatMessage>()
            verify(delegate).onMessageReceived(captor.capture())
            assertTrue(captor.firstValue.isPrivate)
            verify(delegate, never()).addOrUpdatePeer(any(), any())
        }
    }

    @Test
    fun `directed raw FILE_TRANSFER from HSTS-pinned peer is rejected without noise session`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        handler.clockMs = { nowMs }
        whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
        whenever(delegate.getPeerNickname(peerID)).thenReturn(nickname)
        whenever(delegate.verifySignature(any(), eq(peerID))).thenReturn(true)
        whenever(delegate.hasNoiseSession(peerID)).thenReturn(false)
        whenever(delegate.isPrivateMediaPinned(noiseKey)).thenReturn(true)
        val file = BitchatFilePacket(
            fileName = "downgrade.jpg",
            fileSize = 3,
            mimeType = "image/jpeg",
            content = byteArrayOf(1, 2, 3)
        )
        val packet = BitchatPacket(
            version = 2u,
            type = MessageType.FILE_TRANSFER.value,
            senderID = peerID.hexToBytes(),
            recipientID = myPeerID.hexToBytes(),
            timestamp = nowMs.toULong(),
            payload = file.encode()!!,
            signature = signature,
            ttl = 7u
        )

        assertFalse(handler.handleMessage(RoutedPacket(packet, peerID, "direct-link")))
        verify(delegate).isPrivateMediaPinned(noiseKey)
        verify(delegate, never()).onMessageReceived(any())
        verify(delegate, never()).addOrUpdatePeer(any(), any())
        Unit
    }

    @Test
    fun `directed MESSAGE carrying file TLV is rejected when unpinned and pinned`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        handler.clockMs = { nowMs }
        whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
        whenever(delegate.getPeerNickname(peerID)).thenReturn(nickname)
        whenever(delegate.verifySignature(any(), eq(peerID))).thenReturn(true)
        val file = BitchatFilePacket(
            fileName = "disguised.jpg",
            fileSize = 3,
            mimeType = "image/jpeg",
            content = byteArrayOf(1, 2, 3)
        )
        val packet = BitchatPacket(
            version = 2u,
            type = MessageType.MESSAGE.value,
            senderID = peerID.hexToBytes(),
            recipientID = myPeerID.hexToBytes(),
            timestamp = nowMs.toULong(),
            payload = file.encode()!!,
            signature = signature,
            ttl = 7u
        )

        whenever(delegate.isPrivateMediaPinned(noiseKey)).thenReturn(false)
        assertFalse(handler.handleMessage(RoutedPacket(packet, peerID, "direct-link")))
        whenever(delegate.isPrivateMediaPinned(noiseKey)).thenReturn(true)
        assertFalse(handler.handleMessage(RoutedPacket(packet, peerID, "direct-link")))
        verify(delegate, never()).onMessageReceived(any())
        verify(delegate, never()).addOrUpdatePeer(any(), any())
        Unit
    }

    @Test
    fun `directed plaintext MESSAGE and malformed FILE_TRANSFER never fall back to public mesh`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        handler.clockMs = { nowMs }
        whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
        whenever(delegate.getPeerNickname(peerID)).thenReturn(nickname)
        whenever(delegate.verifySignature(any(), eq(peerID))).thenReturn(true)
        whenever(delegate.isPrivateMediaPinned(noiseKey)).thenReturn(false)

        val directedText = BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = peerID.hexToBytes(),
            recipientID = myPeerID.hexToBytes(),
            timestamp = nowMs.toULong(),
            payload = "spoofed mesh line".toByteArray(Charsets.UTF_8),
            signature = signature,
            ttl = 7u
        )
        val malformedFile = BitchatPacket(
            version = 2u,
            type = MessageType.FILE_TRANSFER.value,
            senderID = peerID.hexToBytes(),
            recipientID = myPeerID.hexToBytes(),
            timestamp = nowMs.toULong(),
            payload = byteArrayOf(0x01, 0x05),
            signature = signature,
            ttl = 7u
        )

        assertFalse(handler.handleMessage(RoutedPacket(directedText, peerID, "direct-link")))
        assertFalse(handler.handleMessage(RoutedPacket(malformedFile, peerID, "direct-link")))
        verify(delegate, never()).onMessageReceived(any())
        verify(delegate, never()).addOrUpdatePeer(any(), any())
        Unit
    }

    @Test
    fun `directed raw FILE_TRANSFER enforces 15m past and 10m future freshness bounds`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        handler.clockMs = { nowMs }
        whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
        whenever(delegate.getPeerNickname(peerID)).thenReturn(nickname)
        whenever(delegate.verifySignature(any(), eq(peerID))).thenReturn(true)
        whenever(delegate.isPrivateMediaPinned(noiseKey)).thenReturn(false)
        val filePayload = BitchatFilePacket(
            fileName = "legacy-bounds.jpg",
            fileSize = 3,
            mimeType = "image/jpeg",
            content = byteArrayOf(1, 2, 3)
        ).encode()!!
        fun packetAt(ts: ULong) = RoutedPacket(
            BitchatPacket(
                version = 2u,
                type = MessageType.FILE_TRANSFER.value,
                senderID = peerID.hexToBytes(),
                recipientID = myPeerID.hexToBytes(),
                timestamp = ts,
                payload = filePayload,
                signature = signature,
                ttl = 7u
            ),
            peerID,
            "direct-link"
        )

        val tooOld = (nowMs - BroadcastPacketPolicy.SHORT_PACKET_MAX_AGE_MS - 1L).toULong()
        val tooFuture = (nowMs + AnnouncementIdentityValidator.MAX_CLOCK_SKEW_MS + 1L).toULong()
        assertFalse(handler.handleMessage(packetAt(tooOld)))
        assertFalse(handler.handleMessage(packetAt(tooFuture)))
        assertFalse(handler.handleMessage(packetAt(ULong.MAX_VALUE)))
        verify(delegate, never()).onMessageReceived(any())

        val oldestAllowed = (nowMs - BroadcastPacketPolicy.SHORT_PACKET_MAX_AGE_MS).toULong()
        val newestAllowed = (nowMs + AnnouncementIdentityValidator.MAX_CLOCK_SKEW_MS).toULong()
        assertTrue(handler.handleMessage(packetAt(oldestAllowed)))
        assertTrue(handler.handleMessage(packetAt(newestAllowed)))
        verify(delegate, times(2)).onMessageReceived(any())
    }

    @Test
    fun `directed raw FILE_TRANSFER fails closed without bound noise key or delegate`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        handler.clockMs = { nowMs }
        whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        whenever(delegate.getPeerNickname(peerID)).thenReturn(nickname)
        whenever(delegate.verifySignature(any(), eq(peerID))).thenReturn(true)
        whenever(delegate.isPrivateMediaPinned(any())).thenReturn(false)
        val packet = BitchatPacket(
            version = 2u,
            type = MessageType.FILE_TRANSFER.value,
            senderID = peerID.hexToBytes(),
            recipientID = myPeerID.hexToBytes(),
            timestamp = nowMs.toULong(),
            payload = BitchatFilePacket(
                fileName = "unbound.jpg",
                fileSize = 3,
                mimeType = "image/jpeg",
                content = byteArrayOf(1, 2, 3)
            ).encode()!!,
            signature = signature,
            ttl = 7u
        )

        // Missing PeerInfo
        whenever(delegate.getPeerInfo(peerID)).thenReturn(null)
        assertFalse(handler.handleMessage(RoutedPacket(packet, peerID, "direct-link")))

        // Missing noisePublicKey
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo().copy(noisePublicKey = null))
        assertFalse(handler.handleMessage(RoutedPacket(packet, peerID, "direct-link")))

        // Mismatched noisePublicKey for peerID
        whenever(delegate.getPeerInfo(peerID)).thenReturn(
            verifiedPeerInfo().copy(noisePublicKey = ByteArray(32) { 0x7E })
        )
        assertFalse(handler.handleMessage(RoutedPacket(packet, peerID, "direct-link")))

        // Missing delegate
        handler.delegate = null
        assertFalse(handler.handleMessage(RoutedPacket(packet, peerID, "direct-link")))
        verify(delegate, never()).onMessageReceived(any())
    }

    @Test
    fun `directed raw FILE_TRANSFER fails closed when pin lookup throws`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        handler.clockMs = { nowMs }
        whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
        whenever(delegate.getPeerNickname(peerID)).thenReturn(nickname)
        whenever(delegate.verifySignature(any(), eq(peerID))).thenReturn(true)
        whenever(delegate.isPrivateMediaPinned(noiseKey)).thenThrow(IllegalStateException("pin read failed"))
        val packet = BitchatPacket(
            version = 2u,
            type = MessageType.FILE_TRANSFER.value,
            senderID = peerID.hexToBytes(),
            recipientID = myPeerID.hexToBytes(),
            timestamp = nowMs.toULong(),
            payload = BitchatFilePacket(
                fileName = "pin-error.jpg",
                fileSize = 3,
                mimeType = "image/jpeg",
                content = byteArrayOf(1, 2, 3)
            ).encode()!!,
            signature = signature,
            ttl = 7u
        )

        assertFalse(handler.handleMessage(RoutedPacket(packet, peerID, "direct-link")))
        verify(delegate, never()).onMessageReceived(any())
        verify(delegate, never()).addOrUpdatePeer(any(), any())
        Unit
    }

    @Test
    fun `directed raw FILE_TRANSFER propagates coroutine CancellationException`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        handler.clockMs = { nowMs }
        whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
        whenever(delegate.getPeerNickname(peerID)).thenReturn(nickname)
        whenever(delegate.verifySignature(any(), eq(peerID))).thenReturn(true)
        whenever(delegate.isPrivateMediaPinned(noiseKey)).thenThrow(
            kotlinx.coroutines.CancellationException("cancelled")
        )
        val packet = BitchatPacket(
            version = 2u,
            type = MessageType.FILE_TRANSFER.value,
            senderID = peerID.hexToBytes(),
            recipientID = myPeerID.hexToBytes(),
            timestamp = nowMs.toULong(),
            payload = BitchatFilePacket(
                fileName = "cancel.jpg",
                fileSize = 3,
                mimeType = "image/jpeg",
                content = byteArrayOf(1, 2, 3)
            ).encode()!!,
            signature = signature,
            ttl = 7u
        )

        var cancelled = false
        try {
            handler.handleMessage(RoutedPacket(packet, peerID, "direct-link"))
        } catch (_: kotlinx.coroutines.CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        verify(delegate, never()).onMessageReceived(any())
    }

    @Test
    fun `removing peer during directed delivery does not recreate it`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        val pm = PeerManager().apply { clockMs = { nowMs } }
        try {
            pm.updatePeerInfoFromVerifiedAnnouncement(
                peerID = peerID,
                nickname = nickname,
                noisePublicKey = noiseKey,
                signingPublicKey = signingKey,
                isVerified = true,
                capabilities = null
            )
            handler.clockMs = { nowMs }
            whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
            whenever(delegate.getPeerInfo(peerID)).thenAnswer { pm.getPeerInfo(peerID) }
            whenever(delegate.getPeerNickname(peerID)).thenAnswer { pm.getPeerNickname(peerID) }
            whenever(delegate.verifySignature(any(), eq(peerID))).thenReturn(true)
            whenever(delegate.isPrivateMediaPinned(noiseKey)).thenReturn(false)
            whenever(delegate.onMessageReceived(any())).thenAnswer { pm.removePeer(peerID) }

            val packet = BitchatPacket(
                version = 2u,
                type = MessageType.FILE_TRANSFER.value,
                senderID = peerID.hexToBytes(),
                recipientID = myPeerID.hexToBytes(),
                timestamp = nowMs.toULong(),
                payload = BitchatFilePacket(
                    fileName = "depart.jpg",
                    fileSize = 3,
                    mimeType = "image/jpeg",
                    content = byteArrayOf(1, 2, 3)
                ).encode()!!,
                signature = signature,
                ttl = 7u
            )

            assertTrue(handler.handleMessage(RoutedPacket(packet, peerID, "direct-link")))
            assertNull(pm.getPeerInfo(peerID))
            pm.updatePeerLastSeen(peerID)
            assertNull(pm.getPeerInfo(peerID))
        } finally {
            pm.shutdown()
        }
    }

    @Test
    fun `directed raw FILE_TRANSFER enforces policy on literal TLV vector`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        handler.clockMs = { nowMs }
        whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
        whenever(delegate.getPeerNickname(peerID)).thenReturn(nickname)
        whenever(delegate.verifySignature(any(), eq(peerID))).thenReturn(true)
        val vectorPayload = "01000161020004000000020300016d0400000002dead".hexToBytes()
        val packet = BitchatPacket(
            version = 2u,
            type = MessageType.FILE_TRANSFER.value,
            senderID = peerID.hexToBytes(),
            recipientID = myPeerID.hexToBytes(),
            timestamp = nowMs.toULong(),
            payload = vectorPayload,
            signature = signature,
            ttl = 7u
        )

        whenever(delegate.isPrivateMediaPinned(noiseKey)).thenReturn(false)
        assertTrue(handler.handleMessage(RoutedPacket(packet, peerID, "direct-link")))
        val captor = argumentCaptor<com.bitchat.android.model.BitchatMessage>()
        verify(delegate).onMessageReceived(captor.capture())
        assertTrue(captor.firstValue.isPrivate)
        assertTrue(java.io.File(captor.firstValue.content).readBytes().contentEquals("dead".hexToBytes()))

        whenever(delegate.isPrivateMediaPinned(noiseKey)).thenReturn(true)
        assertFalse(handler.handleMessage(RoutedPacket(packet, peerID, "direct-link")))
        verify(delegate, times(1)).onMessageReceived(any())
    }

    @Test
    fun `encrypted prerelease iOS Noise 0x09 private media is delivered`() {
        runBlocking {
            val file = BitchatFilePacket(
                fileName = "prerelease-ios.pdf",
                fileSize = 4,
                mimeType = "application/pdf",
                content = byteArrayOf(1, 2, 3, 4)
            )
            val prereleasePlaintext = byteArrayOf(0x09) + file.encode()!!
            val ciphertext = byteArrayOf(0x41, 0x42, 0x43)
            whenever(delegate.decryptFromPeer(any(), eq(peerID))).thenReturn(
                NoiseDecryptionResult(prereleasePlaintext, authenticatedSession)
            )
            whenever(delegate.getPeerNickname(peerID)).thenReturn(nickname)
            whenever(delegate.getMyNickname()).thenReturn("me")
            whenever(delegate.encryptForPeer(any(), eq(peerID))).thenReturn(byteArrayOf(0x55))

            val outerPacket = BitchatPacket(
                version = 2u,
                type = MessageType.NOISE_ENCRYPTED.value,
                senderID = peerID.hexToBytes(),
                recipientID = myPeerID.hexToBytes(),
                timestamp = System.currentTimeMillis().toULong(),
                payload = ciphertext,
                signature = signature,
                ttl = 7u
            )

            handler.handleNoiseEncrypted(RoutedPacket(outerPacket, peerID, "direct-link"))

            verify(delegate).decryptFromPeer(ciphertext, peerID)
            verify(delegate).onMessageReceived(any())
        }
    }

    @Test
    fun `an encrypted private photo takes the ID both ends derive and is acknowledged by it`() {
        runBlocking {
            val sharedID = receiveEncryptedPhoto(alreadyHere = false)

            argumentCaptor<com.bitchat.android.model.BitchatMessage>().apply {
                verify(delegate).onMessageReceived(capture())
                assertEquals(sharedID, firstValue.id)
            }
            verify(delegate).encryptForPeer(eq(deliveryAck(sharedID)), eq(peerID))
        }
    }

    @Test
    fun `a resent photo that is already here is acknowledged again but not stored twice`() {
        runBlocking {
            val sharedID = receiveEncryptedPhoto(alreadyHere = true)

            verify(delegate, never()).onMessageReceived(any())
            verify(delegate).encryptForPeer(eq(deliveryAck(sharedID)), eq(peerID))
        }
    }

    private suspend fun receiveEncryptedPhoto(alreadyHere: Boolean): String {
        val fileName = "img_20260101_000000_11111111-2222-3333-4444-555555555555.jpg"
        val sharedID = com.bitchat.android.model.PrivateMediaMessageIdentity
            .stableID(peerID, myPeerID, fileName)!!
        val file = BitchatFilePacket(
            fileName = fileName,
            fileSize = 4,
            mimeType = "image/jpeg",
            content = byteArrayOf(1, 2, 3, 4)
        )
        val ciphertext = byteArrayOf(0x41, 0x42, 0x43)
        whenever(delegate.decryptFromPeer(any(), eq(peerID))).thenReturn(
            NoiseDecryptionResult(
                NoisePayload(NoisePayloadType.FILE_TRANSFER, file.encode()!!).encode(),
                authenticatedSession
            )
        )
        whenever(delegate.hasMessage(sharedID)).thenReturn(alreadyHere)
        whenever(delegate.getPeerNickname(peerID)).thenReturn(nickname)
        whenever(delegate.getMyNickname()).thenReturn("me")
        whenever(delegate.encryptForPeer(any(), eq(peerID))).thenReturn(byteArrayOf(0x55))

        handler.handleNoiseEncrypted(
            RoutedPacket(
                BitchatPacket(
                    version = 2u,
                    type = MessageType.NOISE_ENCRYPTED.value,
                    senderID = peerID.hexToBytes(),
                    recipientID = myPeerID.hexToBytes(),
                    timestamp = System.currentTimeMillis().toULong(),
                    payload = ciphertext,
                    signature = signature,
                    ttl = 7u
                ),
                peerID,
                "direct-link"
            )
        )
        return sharedID
    }

    private fun deliveryAck(messageID: String): ByteArray =
        NoisePayload(NoisePayloadType.DELIVERED, messageID.toByteArray(Charsets.UTF_8)).encode()

    @Test
    fun `valid encrypted peer state is delivered and malformed state is ignored`() = runBlocking {
        val state = AuthenticatedPeerState(PeerCapabilities.PRIVATE_MEDIA, signingKey)
        val validCiphertext = byteArrayOf(0x31)
        val malformedCiphertext = byteArrayOf(0x32)
        whenever(delegate.decryptFromPeer(validCiphertext, peerID)).thenReturn(
            NoiseDecryptionResult(
                NoisePayload(NoisePayloadType.PEER_STATE, state.encode()).encode(),
                authenticatedSession
            )
        )
        whenever(delegate.decryptFromPeer(malformedCiphertext, peerID)).thenReturn(
            NoiseDecryptionResult(
                NoisePayload(NoisePayloadType.PEER_STATE, byteArrayOf(0x01, 0x01)).encode(),
                authenticatedSession
            )
        )
        val base = BitchatPacket(
            version = 1u,
            type = MessageType.NOISE_ENCRYPTED.value,
            senderID = peerID.hexToBytes(),
            recipientID = myPeerID.hexToBytes(),
            timestamp = System.currentTimeMillis().toULong(),
            payload = validCiphertext,
            ttl = 7u
        )

        handler.handleNoiseEncrypted(RoutedPacket(base, peerID, "direct-link"))
        handler.handleNoiseEncrypted(
            RoutedPacket(base.copy(payload = malformedCiphertext), peerID, "direct-link")
        )

        verify(delegate).onAuthenticatedPeerStateReceived(peerID, state, authenticatedSession)
    }

    @Test
    fun `first self-signed announce cannot claim an ID derived from another Noise key`() = runBlocking {
        val attackerNoiseKey = ByteArray(32) { 0x6B }
        val packet = announcePacket(ageMs = 0, noisePublicKey = attackerNoiseKey)

        val result = handler.handleAnnounce(RoutedPacket(packet, peerID, "direct-link"))

        assertFalse("A valid self-signature cannot bind an attacker key to a victim ID", result)
        verify(delegate, never()).verifyEd25519Signature(any(), any(), any())
        verify(delegate, never()).updatePeerInfoFromVerifiedAnnouncement(
            any(), any(), any(), any(), any(), anyOrNull(), anyOrNull(), any()
        )
        Unit
    }

    @Test
    fun `announce requires a 32-byte Noise static key before peer update`() = runBlocking {
        val malformedNoiseKey = ByteArray(31) { 0x0B }
        val packet = announcePacket(ageMs = 0, noisePublicKey = malformedNoiseKey)

        val result = handler.handleAnnounce(RoutedPacket(packet, peerID, "direct-link"))

        assertFalse(result)
        verify(delegate, never()).verifyEd25519Signature(any(), any(), any())
        verify(delegate, never()).updatePeerInfoFromVerifiedAnnouncement(
            any(), any(), any(), any(), any(), anyOrNull(), anyOrNull(), any()
        )
        Unit
    }

    @Test
    fun `announce packet sender cannot be processed under a different routed peer ID`() = runBlocking {
        val otherPeerID = NoisePeerIdentity.derivePeerID(ByteArray(32) { 0x21 })!!
        val packet = announcePacket(ageMs = 0)

        val result = handler.handleAnnounce(RoutedPacket(packet, otherPeerID, "relay-link"))

        assertFalse(result)
        verify(delegate, never()).verifyEd25519Signature(any(), any(), any())
        verify(delegate, never()).updatePeerInfoFromVerifiedAnnouncement(
            any(), any(), any(), any(), any(), anyOrNull(), anyOrNull(), any()
        )
        Unit
    }

    @Test
    fun `known peer signing key cannot be replaced without bound Noise session`() = runBlocking {
        whenever(delegate.getPeerInfo(peerID)).thenReturn(peerInfo(signingPublicKey = ByteArray(32) { 0x44 }))
        whenever(delegate.hasNoiseSession(peerID)).thenReturn(false)
        val packet = announcePacket(ageMs = 0)

        val result = handler.handleAnnounce(RoutedPacket(packet, peerID, "direct-link"))

        assertFalse(result)
        verify(delegate, never()).updatePeerInfoFromVerifiedAnnouncement(
            any(), any(), any(), any(), any(), anyOrNull(), anyOrNull(), any()
        )
        Unit
    }

    @Test
    fun `ambient bound Noise session does not authorize signing key replacement`() = runBlocking {
        whenever(delegate.getPeerInfo(peerID)).thenReturn(peerInfo(signingPublicKey = ByteArray(32) { 0x44 }))
        whenever(delegate.hasNoiseSession(peerID)).thenReturn(true)
        val packet = announcePacket(ageMs = 0)

        val result = handler.handleAnnounce(RoutedPacket(packet, peerID, "direct-link"))

        assertFalse(result)
        verify(delegate, never()).updatePeerInfoFromVerifiedAnnouncement(
            any(), any(), any(), any(), any(), anyOrNull(), anyOrNull(), any()
        )
        Unit
    }

    @Test
    fun `persisted authenticated Ed key rejects copied-static preannounce after restart`() = runBlocking {
        whenever(delegate.getAuthenticatedSigningKey(any())).thenReturn(ByteArray(32) { 0x44 })
        val packet = announcePacket(ageMs = 0)

        val result = handler.handleAnnounce(RoutedPacket(packet, peerID, "direct-link"))

        assertFalse(result)
        verify(delegate, never()).updatePeerInfoFromVerifiedAnnouncement(
            any(), any(), any(), any(), any(), anyOrNull(), anyOrNull(), any()
        )
        Unit
    }

    @Test
    fun `repeated decrypt failures reset stale session and re-handshake`() = runBlocking {
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
        whenever(delegate.decryptFromPeer(any(), eq(peerID))).thenReturn(null)
        whenever(delegate.hasNoiseSession(peerID)).thenReturn(true)
        val packet = encryptedPacket()

        repeat(2) {
            assertFalse(handler.handleNoiseEncrypted(RoutedPacket(packet, peerID, "direct-link")))
        }
        verify(delegate, never()).removeNoiseSession(any())
        verify(delegate, never()).initiateNoiseHandshake(any())

        assertFalse(handler.handleNoiseEncrypted(RoutedPacket(packet, peerID, "direct-link")))
        verify(delegate).removeNoiseSession(peerID)
        verify(delegate).initiateNoiseHandshake(peerID)
    }

    @Test
    fun `successful decrypt resets the failure counter`() = runBlocking {
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
        whenever(delegate.hasNoiseSession(peerID)).thenReturn(true)
        val plaintext = NoisePayload(NoisePayloadType.DELIVERED, "id-1".toByteArray()).encode()
        whenever(delegate.decryptFromPeer(any(), eq(peerID)))
            .thenReturn(null)
            .thenReturn(null)
            .thenReturn(NoiseDecryptionResult(plaintext, authenticatedSession))
            .thenReturn(null)
            .thenReturn(null)
        val packet = encryptedPacket()

        repeat(5) {
            handler.handleNoiseEncrypted(RoutedPacket(packet, peerID, "direct-link"))
        }

        verify(delegate, never()).removeNoiseSession(any())
        verify(delegate, never()).initiateNoiseHandshake(any())
    }

    @Test
    fun `decrypt failures without an established session start a handshake for verified peer`() = runBlocking {
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
        whenever(delegate.decryptFromPeer(any(), eq(peerID))).thenReturn(null)
        whenever(delegate.hasNoiseSession(peerID)).thenReturn(false)
        val packet = encryptedPacket()

        assertFalse(handler.handleNoiseEncrypted(RoutedPacket(packet, peerID, "direct-link")))

        verify(delegate, never()).removeNoiseSession(any())
        verify(delegate).initiateNoiseHandshake(peerID)
    }

    @Test
    fun `decrypt failures from unknown or unverified peers never initiate handshake or reset`() = runBlocking {
        whenever(delegate.decryptFromPeer(any(), eq(peerID))).thenReturn(null)
        whenever(delegate.hasNoiseSession(peerID)).thenReturn(false)
        val packet = encryptedPacket()

        // Unknown peer (getPeerInfo == null)
        assertFalse(handler.handleNoiseEncrypted(RoutedPacket(packet, peerID, "direct-link")))

        // Known but unverified peer
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo(isVerified = false))
        assertFalse(handler.handleNoiseEncrypted(RoutedPacket(packet, peerID, "direct-link")))

        verify(delegate, never()).removeNoiseSession(any())
        verify(delegate, never()).initiateNoiseHandshake(any())
    }

    @Test
    fun `decrypt failures with invalid packet signature never initiate handshake or reset`() = runBlocking {
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
        whenever(delegate.decryptFromPeer(any(), eq(peerID))).thenReturn(null)
        whenever(delegate.verifyEd25519Signature(any(), any(), any())).thenReturn(false)
        val signedPacket = encryptedPacket(signature = signature)

        whenever(delegate.hasNoiseSession(peerID)).thenReturn(false)
        assertFalse(handler.handleNoiseEncrypted(RoutedPacket(signedPacket, peerID, "direct-link")))

        whenever(delegate.hasNoiseSession(peerID)).thenReturn(true)
        repeat(4) {
            assertFalse(handler.handleNoiseEncrypted(RoutedPacket(signedPacket, peerID, "direct-link")))
        }

        verify(delegate, never()).removeNoiseSession(any())
        verify(delegate, never()).initiateNoiseHandshake(any())
    }

    @Test
    fun `relayed decrypt failure is ignored when another transport holds an established session`() = runBlocking {
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
        whenever(delegate.decryptFromPeer(any(), eq(peerID))).thenReturn(null)
        whenever(delegate.hasNoiseSession(peerID)).thenReturn(false)
        whenever(delegate.hasOtherTransportNoiseSession(peerID)).thenReturn(true)
        val bridgedPacket = encryptedPacket(ttl = (AppConstants.MESSAGE_TTL_HOPS.toInt() - 1).toUByte())

        assertFalse(handler.handleNoiseEncrypted(RoutedPacket(bridgedPacket, peerID, "direct-link")))

        verify(delegate, never()).initiateNoiseHandshake(any())

        // Direct packet on this transport (full TTL) still initiates recovery.
        val directPacket = encryptedPacket(ttl = AppConstants.MESSAGE_TTL_HOPS)
        assertFalse(handler.handleNoiseEncrypted(RoutedPacket(directPacket, peerID, "direct-link")))
        verify(delegate).initiateNoiseHandshake(peerID)
    }

    @Test
    fun `successful decrypt reports the packet as valid`() = runBlocking {
        val plaintext = NoisePayload(NoisePayloadType.DELIVERED, "id-2".toByteArray()).encode()
        whenever(delegate.decryptFromPeer(any(), eq(peerID))).thenReturn(
            NoiseDecryptionResult(plaintext, authenticatedSession)
        )

        assertTrue(handler.handleNoiseEncrypted(RoutedPacket(encryptedPacket(), peerID, "direct-link")))
    }

    private class RecordingVideoSink : LiveVideoSink {
        val frames = mutableListOf<ByteArray>()

        override fun handleFrame(
            peerID: String,
            nickname: String,
            isPrivate: Boolean,
            payload: ByteArray,
            timestampMs: Long
        ): Boolean {
            frames += payload
            return true
        }

        override fun absorbFinalizedVideo(message: com.bitchat.android.model.BitchatMessage): Boolean = false
    }

    private fun publicVideoPacket(payload: ByteArray, recipient: ByteArray?) = BitchatPacket(
        version = 1u,
        type = MessageType.VIDEO_FRAME.value,
        senderID = MeshPacketUtils.hexStringToByteArray(peerID),
        recipientID = recipient,
        timestamp = System.currentTimeMillis().toULong(),
        payload = payload,
        signature = signature,
        ttl = 1u
    )

    private val videoStreamID = ByteArray(8) { (0x30 + it).toByte() }
    private val videoMedia = com.bitchat.android.features.video.VideoBurstPacket.create(
        videoStreamID,
        0,
        com.bitchat.android.features.video.VideoBurstPacket.Kind.Canceled
    )!!.encode()
    private val videoReport = com.bitchat.android.features.video.VideoBurstPacket.create(
        videoStreamID,
        0,
        com.bitchat.android.features.video.VideoBurstPacket.Kind.Feedback(false, 40, 10, 10)
    )!!.encode()

    private fun withVideoSink(block: (RecordingVideoSink) -> Unit) {
        val previous = LiveVideoIngress.sink
        val sink = RecordingVideoSink()
        LiveVideoIngress.sink = sink
        try {
            whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
            whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
            block(sink)
        } finally {
            LiveVideoIngress.sink = previous
        }
    }

    @Test
    fun `public live video media must be broadcast and a viewer report must be addressed`() = withVideoSink { sink ->
        val me = MeshPacketUtils.hexStringToByteArray(myPeerID)
        assertTrue(handler.handlePublicVideoFrame(RoutedPacket(publicVideoPacket(videoMedia, SpecialRecipients.BROADCAST), peerID)))
        assertTrue(handler.handlePublicVideoFrame(RoutedPacket(publicVideoPacket(videoReport, me), peerID)))
        assertEquals(2, sink.frames.size)

        // Media aimed at one peer and a report sent to everyone are both refused, so neither
        // is read here nor relayed.
        assertFalse(handler.handlePublicVideoFrame(RoutedPacket(publicVideoPacket(videoMedia, me), peerID)))
        assertFalse(handler.handlePublicVideoFrame(RoutedPacket(publicVideoPacket(videoReport, SpecialRecipients.BROADCAST), peerID)))
        assertEquals(2, sink.frames.size)
    }

    @Test
    fun `a viewer report for another streamer is relayed without being read`() = withVideoSink { sink ->
        val other = MeshPacketUtils.hexStringToByteArray("5555666677778888")
        assertTrue(handler.handlePublicVideoFrame(RoutedPacket(publicVideoPacket(videoReport, other), peerID)))
        assertTrue("another streamer's report must never reach the local player", sink.frames.isEmpty())

        // A malformed one is not relayed either.
        val malformed = videoReport.copyOf(videoReport.size - 1)
        assertFalse(handler.handlePublicVideoFrame(RoutedPacket(publicVideoPacket(malformed, other), peerID)))
    }

    @Test
    fun `a viewer report from an unverified peer is refused`() = withVideoSink { sink ->
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo(isVerified = false))
        val me = MeshPacketUtils.hexStringToByteArray(myPeerID)
        assertFalse(handler.handlePublicVideoFrame(RoutedPacket(publicVideoPacket(videoReport, me), peerID)))
        assertTrue(sink.frames.isEmpty())
    }

    private fun verifiedPeerInfo(isVerified: Boolean = true): PeerInfo = PeerInfo(
        id = peerID,
        nickname = nickname,
        isConnected = true,
        isDirectConnection = true,
        noisePublicKey = noiseKey,
        signingPublicKey = signingKey,
        isVerifiedNickname = isVerified,
        lastSeen = System.currentTimeMillis()
    )

    private fun encryptedPacket(
        ttl: UByte = AppConstants.MESSAGE_TTL_HOPS,
        signature: ByteArray? = null
    ): BitchatPacket = BitchatPacket(
        version = 1u,
        type = MessageType.NOISE_ENCRYPTED.value,
        senderID = peerID.hexToBytes(),
        recipientID = myPeerID.hexToBytes(),
        timestamp = System.currentTimeMillis().toULong(),
        payload = byteArrayOf(0x41, 0x42, 0x43),
        signature = signature,
        ttl = ttl
    )

    private fun announcePacket(
        ageMs: Long,
        ttl: UByte = (AppConstants.MESSAGE_TTL_HOPS.toInt() - 1).toUByte(),
        capabilities: PeerCapabilities? = null,
        noisePublicKey: ByteArray = noiseKey,
        nickname: String = this.nickname
    ): BitchatPacket {
        val announcement = IdentityAnnouncement(
            nickname = nickname,
            noisePublicKey = noisePublicKey,
            signingPublicKey = signingKey,
            capabilities = capabilities
        )
        return BitchatPacket(
            version = 1u,
            type = MessageType.ANNOUNCE.value,
            senderID = peerID.hexToBytes(),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (System.currentTimeMillis() - ageMs).toULong(),
            payload = announcement.encode()!!,
            signature = signature,
            ttl = ttl
        )
    }

    private fun String.hexToBytes(): ByteArray {
        return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }

    private fun peerInfo(signingPublicKey: ByteArray) = PeerInfo(
        id = peerID,
        nickname = nickname,
        isConnected = true,
        isDirectConnection = true,
        noisePublicKey = noiseKey,
        signingPublicKey = signingPublicKey,
        isVerifiedNickname = true,
        lastSeen = System.currentTimeMillis()
    )

    @Test
    fun `group messages are delivered only when acceptable`() {
        val nowMs = 1_700_000_000_000L
        val envelope = listOf(1 to 16, 2 to 4, 3 to 12, 4 to 17).flatMap { (type, length) ->
            listOf(type.toByte(), 0, length.toByte()) + List(length) { 0x2A.toByte() }
        }.toByteArray()
        fun routed(timestampMs: Long) = RoutedPacket(
            BitchatPacket(
                type = MessageType.GROUP_MESSAGE.value,
                senderID = ByteArray(8) { 0x22 },
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = timestampMs.toULong(),
                payload = envelope,
                ttl = 7u
            ),
            peerID
        )

        assertFalse(handler.handleGroupMessage(routed(nowMs + 120_001), nowMs))
        verify(delegate, never()).onGroupMessageReceived(any(), any())

        assertTrue(handler.handleGroupMessage(routed(nowMs), nowMs))
        verify(delegate).onGroupMessageReceived(eq(envelope), eq(nowMs))
    }

    @Test
    fun `broadcast messages and file transfers enforce 6h and 15m age limits with 2m future skew`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        handler.clockMs = { nowMs }
        whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        whenever(delegate.getPeerInfo(peerID)).thenReturn(verifiedPeerInfo())
        whenever(delegate.getPeerNickname(peerID)).thenReturn(nickname)

        fun broadcastMessage(timestampMs: Long) = RoutedPacket(
            BitchatPacket(
                version = 1u,
                type = MessageType.MESSAGE.value,
                senderID = peerID.hexToBytes(),
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = timestampMs.toULong(),
                payload = "hello".toByteArray(),
                signature = signature,
                ttl = 7u
            ),
            peerID
        )

        // > 6h old and > 2m future broadcast MESSAGE rejected
        assertFalse(handler.handleMessage(broadcastMessage(nowMs - BroadcastPacketPolicy.PUBLIC_MESSAGE_MAX_AGE_MS - 1L)))
        assertFalse(handler.handleMessage(broadcastMessage(nowMs + BroadcastPacketPolicy.PUBLIC_PACKET_FUTURE_SKEW_MS + 1L)))
        verify(delegate, never()).onMessageReceived(any())

        // Within 6h and within +2m skew accepted
        assertTrue(handler.handleMessage(broadcastMessage(nowMs + BroadcastPacketPolicy.PUBLIC_PACKET_FUTURE_SKEW_MS)))
        verify(delegate).onMessageReceived(any())

        // Broadcast FILE_TRANSFER older than 15m rejected
        val file = BitchatFilePacket(
            fileName = "clip.txt",
            fileSize = 3,
            mimeType = "text/plain",
            content = byteArrayOf(1, 2, 3)
        )
        val staleFile = RoutedPacket(
            BitchatPacket(
                version = 2u,
                type = MessageType.FILE_TRANSFER.value,
                senderID = peerID.hexToBytes(),
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = (nowMs - BroadcastPacketPolicy.SHORT_PACKET_MAX_AGE_MS - 1L).toULong(),
                payload = file.encode()!!,
                signature = signature,
                ttl = 7u
            ),
            peerID
        )
        assertFalse(handler.handleMessage(staleFile))
    }

    @Test
    fun `handleNostrCarrier obeys Wear OS strict TLV and geohash rules when bridge handler is null`() = runBlocking {
        MeshBridgeTraffic.handler = null
        fun routedCarrier(payload: ByteArray, recipientID: ByteArray = SpecialRecipients.BROADCAST) = RoutedPacket(
            BitchatPacket(
                version = 1u,
                type = MessageType.NOSTR_CARRIER.value,
                senderID = peerID.hexToBytes(),
                recipientID = recipientID,
                timestamp = System.currentTimeMillis().toULong(),
                payload = payload,
                signature = null,
                ttl = 5u
            ),
            peerID
        )

        val validBroadcast = requireNotNull(
            com.bitchat.android.model.NostrCarrierPacket.create(
                com.bitchat.android.model.NostrCarrierPacket.Direction.FROM_BRIDGE,
                "u4pruy",
                """{"id":"ok"}""".toByteArray(Charsets.UTF_8)
            )
        ).encode()
        assertTrue(handler.handleNostrCarrier(routedCarrier(validBroadcast), directedToUs = false))
        assertFalse(handler.handleNostrCarrier(routedCarrier(validBroadcast, myPeerID.hexToBytes()), directedToUs = true))

        val directedInBroadcast = requireNotNull(
            com.bitchat.android.model.NostrCarrierPacket.create(
                com.bitchat.android.model.NostrCarrierPacket.Direction.TO_GATEWAY,
                "u4pruy",
                """{"id":"bad"}""".toByteArray(Charsets.UTF_8)
            )
        ).encode()
        assertFalse(handler.handleNostrCarrier(routedCarrier(directedInBroadcast), directedToUs = false))

        val badBridgeGeohash = requireNotNull(
            com.bitchat.android.model.NostrCarrierPacket.create(
                com.bitchat.android.model.NostrCarrierPacket.Direction.FROM_BRIDGE,
                "u4pru",
                """{"id":"bad-gh"}""".toByteArray(Charsets.UTF_8)
            )
        ).encode()
        assertFalse(handler.handleNostrCarrier(routedCarrier(badBridgeGeohash), directedToUs = false))

        assertFalse(handler.handleNostrCarrier(routedCarrier(byteArrayOf(0x01, 0x00, 0x05)), directedToUs = false))

        // Directed-to-other relay path on Wear OS (handler == null): strict TLV + directed + geohash.
        val otherGateway = "9999888877776666".hexToBytes()
        assertTrue(handler.handleNostrCarrierForRelay(routedCarrier(directedInBroadcast, otherGateway)))
        assertFalse(handler.handleNostrCarrierForRelay(routedCarrier(validBroadcast, otherGateway)))
        val badDirectedBridge = requireNotNull(
            com.bitchat.android.model.NostrCarrierPacket.create(
                com.bitchat.android.model.NostrCarrierPacket.Direction.TO_BRIDGE,
                "u4pru",
                """{"id":"bad-bridge-gh"}""".toByteArray(Charsets.UTF_8)
            )
        ).encode()
        assertFalse(handler.handleNostrCarrierForRelay(routedCarrier(badDirectedBridge, otherGateway)))
        assertFalse(handler.handleNostrCarrierForRelay(routedCarrier(byteArrayOf(0x01, 0x00, 0x05), otherGateway)))
    }

    @Test
    fun `handleNostrCarrier awaits suspending bridge handler verification verdict`() = runBlocking {
        var verdict = false
        var relayVerdict = false
        MeshBridgeTraffic.handler = object : MeshBridgeTrafficHandler {
            override fun runtimeCapabilities(): PeerCapabilities = PeerCapabilities.NONE
            override fun advertisedBridgeCell(): String? = null
            override fun captureOutboundPolicy(): BridgeOutboundPolicy = BridgeOutboundPolicy.DENIED
            override fun onOutgoingPublicMeshMessage(
                content: String,
                senderPeerID: String,
                timestampMs: Long,
                nickname: String?,
                policyAtSend: BridgeOutboundPolicy
            ) = Unit
            override fun onAuthenticatedRadioMessage(stableMessageID: String) = Unit
            override fun onVerifiedAnnouncement(peerID: String, announcement: IdentityAnnouncement) = Unit
            override suspend fun onNostrCarrier(
                payload: ByteArray,
                fromPeerID: String,
                directedToUs: Boolean
            ): Boolean {
                kotlinx.coroutines.yield()
                return verdict
            }
            override suspend fun verifyDirectedNostrCarrierForRelay(
                payload: ByteArray,
                fromPeerID: String
            ): Boolean {
                kotlinx.coroutines.yield()
                return relayVerdict
            }
        }

        val payload = requireNotNull(
            com.bitchat.android.model.NostrCarrierPacket.create(
                com.bitchat.android.model.NostrCarrierPacket.Direction.FROM_GATEWAY,
                "u4pruy",
                """{"id":"evt"}""".toByteArray(Charsets.UTF_8)
            )
        ).encode()
        val routed = RoutedPacket(
            BitchatPacket(
                version = 1u,
                type = MessageType.NOSTR_CARRIER.value,
                senderID = peerID.hexToBytes(),
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = System.currentTimeMillis().toULong(),
                payload = payload,
                signature = null,
                ttl = 5u
            ),
            peerID
        )

        assertFalse(handler.handleNostrCarrier(routed, directedToUs = false))
        verdict = true
        assertTrue(handler.handleNostrCarrier(routed, directedToUs = false))

        val directedPayload = requireNotNull(
            com.bitchat.android.model.NostrCarrierPacket.create(
                com.bitchat.android.model.NostrCarrierPacket.Direction.TO_GATEWAY,
                "u4pruy",
                """{"id":"evt-dir"}""".toByteArray(Charsets.UTF_8)
            )
        ).encode()
        val directedRouted = RoutedPacket(
            BitchatPacket(
                version = 1u,
                type = MessageType.NOSTR_CARRIER.value,
                senderID = peerID.hexToBytes(),
                recipientID = "9999888877776666".hexToBytes(),
                timestamp = System.currentTimeMillis().toULong(),
                payload = directedPayload,
                signature = null,
                ttl = 5u
            ),
            peerID
        )
        assertFalse(handler.handleNostrCarrierForRelay(directedRouted))
        relayVerdict = true
        assertTrue(handler.handleNostrCarrierForRelay(directedRouted))
    }

    @Test
    fun `handleAnnounce plumbs signed packet timestamp as announcementAtMs rather than local clock`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        val signedPacketTs = nowMs - 45_000L
        handler.clockMs = { nowMs }
        val announce = IdentityAnnouncement(
            nickname = nickname,
            noisePublicKey = noiseKey,
            signingPublicKey = signingKey,
            capabilities = PeerCapabilities.BRIDGE,
            bridgeGeohash = "u4pruy"
        )
        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.ANNOUNCE.value,
            senderID = peerID.hexToBytes(),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = signedPacketTs.toULong(),
            payload = announce.encode()!!,
            signature = signature,
            ttl = 5u
        )

        assertTrue(handler.handleAnnounce(RoutedPacket(packet, peerID, "direct-link")))
        verify(delegate).updatePeerInfoFromVerifiedAnnouncement(
            eq(peerID),
            eq(nickname),
            any(),
            any(),
            eq(true),
            eq(PeerCapabilities.BRIDGE),
            eq("u4pruy"),
            eq(signedPacketTs)
        )
        Unit
    }

    @Test
    fun `historical TTL-0 sync announce records offline key without marking peer online`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        handler.clockMs = { nowMs }
        whenever(
            delegate.recordHistoricalPeerFromVerifiedAnnouncement(any(), any(), any(), any(), any(), any())
        ).thenReturn(true)

        val twoHoursMs = 2 * 60 * 60 * 1_000L
        val announce = IdentityAnnouncement(
            nickname = nickname,
            noisePublicKey = noiseKey,
            signingPublicKey = signingKey
        )
        val syncPacket = BitchatPacket(
            version = 1u,
            type = MessageType.ANNOUNCE.value,
            senderID = peerID.hexToBytes(),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (nowMs - twoHoursMs).toULong(),
            payload = announce.encode()!!,
            signature = signature,
            ttl = AppConstants.SYNC_TTL_HOPS
        )

        val result = handler.handleAnnounceWithResult(RoutedPacket(syncPacket, peerID, "sync-link"))

        assertEquals(AnnounceHandlingResult.HistoricalAccepted, result)
        verify(delegate).recordHistoricalPeerFromVerifiedAnnouncement(
            eq(peerID),
            eq(nickname),
            any(),
            any(),
            eq(nowMs - twoHoursMs),
            eq(false)
        )
        verify(delegate, never()).updatePeerInfoFromVerifiedAnnouncement(
            any(), any(), any(), any(), any(), anyOrNull(), anyOrNull(), any()
        )

        // Same 2-hour-old announce with TTL > 0 (relayed/live) must still be rejected.
        val relayedStale = syncPacket.copy(ttl = 1u)
        assertEquals(
            AnnounceHandlingResult.Rejected,
            handler.handleAnnounceWithResult(RoutedPacket(relayedStale, peerID, "relay-link"))
        )
    }

    @Test
    fun `broadcast message from departed sender verifies via historical key without promoting peer online`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        handler.clockMs = { nowMs }
        val historicalInfo = verifiedPeerInfo().copy(isConnected = false, isDirectConnection = false)
        whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        whenever(delegate.getPeerInfo(peerID)).thenReturn(null)
        whenever(delegate.getPeerNickname(peerID)).thenReturn(null)
        whenever(delegate.getHistoricalPeerInfo(peerID)).thenReturn(historicalInfo)

        val msgPacket = BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = peerID.hexToBytes(),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (nowMs - 2 * 60 * 60 * 1_000L).toULong(),
            payload = "from-departed-peer".toByteArray(),
            signature = signature,
            ttl = AppConstants.SYNC_TTL_HOPS
        )

        assertTrue(handler.handleMessage(RoutedPacket(msgPacket, peerID, "sync-link")))
        argumentCaptor<com.bitchat.android.model.BitchatMessage>().apply {
            verify(delegate).onMessageReceived(capture())
            assertEquals(nickname, firstValue.sender)
            assertEquals("from-departed-peer", firstValue.content)
        }
        verify(delegate, never()).addOrUpdatePeer(any(), any())
        Unit
    }

    @Test
    fun `authenticated Noise PEER_STATE Ed25519 key overrides stale poisoned historical and live peer end-to-end`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        val pm = PeerManager().apply { clockMs = { nowMs } }
        try {
            val staleAttackerEdKey = ByteArray(32) { 0xEE.toByte() }
            val authenticatedEdKey = ByteArray(32) { 0x44 }
            var persistedAuthKey: ByteArray? = null

            handler.clockMs = { nowMs }
            whenever(delegate.getPeerInfo(any())).thenAnswer { inv -> pm.getPeerInfo(inv.getArgument(0)) }
            whenever(delegate.getHistoricalPeerInfo(any())).thenAnswer { inv -> pm.getHistoricalPeerInfo(inv.getArgument(0)) }
            whenever(delegate.getAuthenticatedSigningKey(any())).thenAnswer { inv ->
                val key = inv.getArgument<ByteArray>(0)
                if (key.contentEquals(noiseKey)) persistedAuthKey else null
            }
            whenever(
                delegate.recordHistoricalPeerFromVerifiedAnnouncement(any(), any(), any(), any(), any(), any())
            ).thenAnswer { inv ->
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = inv.getArgument(0),
                    nickname = inv.getArgument(1),
                    noisePublicKey = inv.getArgument(2),
                    signingPublicKey = inv.getArgument(3),
                    announcedAtMs = inv.getArgument(4),
                    forceReplace = inv.getArgument(5)
                )
            }
            whenever(
                delegate.updatePeerInfoFromVerifiedAnnouncement(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull(), any())
            ).thenAnswer { inv ->
                pm.updatePeerInfoFromVerifiedAnnouncement(
                    peerID = inv.getArgument(0),
                    nickname = inv.getArgument(1),
                    noisePublicKey = inv.getArgument(2),
                    signingPublicKey = inv.getArgument(3),
                    isVerified = inv.getArgument(4),
                    capabilities = inv.getArgument(5),
                    bridgeGeohash = inv.getArgument(6),
                    announcementAtMs = inv.getArgument(7)
                )
            }

            // 1. Poison historicalPeers with an attacker Ed25519 key for peerID.
            assertTrue(
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = peerID,
                    nickname = "spoofed",
                    noisePublicKey = noiseKey,
                    signingPublicKey = staleAttackerEdKey,
                    announcedAtMs = nowMs - 2 * 60 * 60 * 1_000L
                )
            )
            assertTrue(pm.getHistoricalPeerInfo(peerID)!!.signingPublicKey!!.contentEquals(staleAttackerEdKey))

            val authAnnouncePayload = IdentityAnnouncement(
                nickname = "real-alice",
                noisePublicKey = noiseKey,
                signingPublicKey = authenticatedEdKey
            ).encode()!!
            val historicalAuthPacket = BitchatPacket(
                version = 1u,
                type = MessageType.ANNOUNCE.value,
                senderID = peerID.hexToBytes(),
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = (nowMs - 60 * 60 * 1_000L).toULong(),
                payload = authAnnouncePayload,
                signature = signature,
                ttl = AppConstants.SYNC_TTL_HOPS
            )
            val liveAuthPacket = historicalAuthPacket.copy(
                timestamp = nowMs.toULong(),
                ttl = 5u
            )

            // 2. Without persisted authenticated Noise PEER_STATE proof, replacement is rejected.
            assertEquals(
                AnnounceHandlingResult.Rejected,
                handler.handleAnnounceWithResult(RoutedPacket(historicalAuthPacket, peerID, "sync-link"))
            )
            assertEquals(
                AnnounceHandlingResult.Rejected,
                handler.handleAnnounceWithResult(RoutedPacket(liveAuthPacket, peerID, "direct-link"))
            )

            // 3. With persisted authenticated Ed25519 key, historical TTL=0 sync announce overrides
            // the poisoned historicalPeers entry via forceReplace = true.
            persistedAuthKey = authenticatedEdKey
            assertEquals(
                AnnounceHandlingResult.HistoricalAccepted,
                handler.handleAnnounceWithResult(RoutedPacket(historicalAuthPacket, peerID, "sync-link"))
            )
            assertTrue(pm.getHistoricalPeerInfo(peerID)!!.signingPublicKey!!.contentEquals(authenticatedEdKey))
            assertEquals("real-alice", pm.getHistoricalPeerInfo(peerID)!!.nickname)

            // 4. Re-poison both historicalPeers and live peers, then deliver a live verified
            // ANNOUNCE matching persisted authenticated Ed25519 key -> must override live peer,
            // purge conflicting stale historicalPeers, and retain authenticatedEdKey on removePeer.
            assertTrue(
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = peerID,
                    nickname = "spoofed-2",
                    noisePublicKey = noiseKey,
                    signingPublicKey = staleAttackerEdKey,
                    announcedAtMs = nowMs - 30 * 60 * 1_000L,
                    forceReplace = true
                )
            )
            pm.updatePeerInfoFromVerifiedAnnouncement(
                peerID = peerID,
                nickname = "spoofed-live",
                noisePublicKey = noiseKey,
                signingPublicKey = staleAttackerEdKey,
                isVerified = true,
                capabilities = PeerCapabilities.LOCAL_SUPPORTED,
                announcementAtMs = nowMs - 10_000L
            )
            val liveResult = handler.handleAnnounceWithResult(RoutedPacket(liveAuthPacket, peerID, "direct-link"))
            assertTrue("Expected live authenticated announce to be accepted", liveResult is AnnounceHandlingResult.Accepted)
            assertTrue(pm.getPeerInfo(peerID)!!.signingPublicKey!!.contentEquals(authenticatedEdKey))
            assertNull("Stale conflicting historical entry must be purged on verified live update", pm.getHistoricalPeerInfo(peerID))

            pm.removePeer(peerID)
            val retained = pm.getHistoricalPeerInfo(peerID)!!
            assertTrue(retained.signingPublicKey!!.contentEquals(authenticatedEdKey))
            assertEquals("real-alice", retained.nickname)
        } finally {
            pm.shutdown()
        }
    }
}
