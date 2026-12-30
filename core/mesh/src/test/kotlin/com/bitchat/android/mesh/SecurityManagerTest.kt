package com.bitchat.android.mesh

import android.os.Build
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.noise.NoiseHandshakeProcessingResult
import com.bitchat.android.noise.NoisePeerIdentity
import com.bitchat.android.noise.NoiseSessionError
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import kotlinx.coroutines.runBlocking
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class SecurityManagerTest {

    private lateinit var securityManager: SecurityManager
    private lateinit var fakeEncryptionService: FakeEncryptionService
    private lateinit var mockDelegate: SecurityManagerDelegate
    
    private val myPeerID = "1111222233334444"
    private val otherPeerID = "aaaabbbbccccdddd"
    // Key pairs (using dummy bytes for mock verification)
    private val otherSigningKey = ByteArray(32) { 0xA }
    private val otherNoiseKey = ByteArray(32) { 0xB }
    private val sessionToken = ByteArray(32) { 0x5C }
    private val unknownPeerID = NoisePeerIdentity.derivePeerID(otherNoiseKey)!!

    private val dummyPayload = "Hello World".toByteArray()
    private val validSignature = ByteArray(64) { 1 }
    private val invalidSignature = ByteArray(64) { 0 }

    // Fake implementation to bypass initialization issues in tests
    open class FakeEncryptionService : EncryptionService(RuntimeEnvironment.getApplication()) {
        var shouldVerify: Boolean = true
        var lastVerifySignature: ByteArray? = null
        var lastVerifyData: ByteArray? = null
        var lastVerifyKey: ByteArray? = null
        var handshakeResult = NoiseHandshakeProcessingResult(null, false)
        var handshakeError: Exception? = null
        var handshakeCalls = 0
        var removePeerCalls = 0

        override fun initialize() {
            // Do nothing to avoid KeyStore access in tests
        }

        override fun verifyEd25519Signature(signature: ByteArray, data: ByteArray, publicKeyBytes: ByteArray): Boolean {
            lastVerifySignature = signature
            lastVerifyData = data
            lastVerifyKey = publicKeyBytes
            
            // Simple logic: if configured to verify, check if signature matches validSignature
            // We use the signature bytes passed in setup()
            if (shouldVerify) {
                 return signature.contentEquals(byteArrayOf(1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1))
            }
            return false
        }

        override fun processHandshakeMessageWithResult(
            data: ByteArray,
            peerID: String
        ): NoiseHandshakeProcessingResult {
            handshakeCalls += 1
            handshakeError?.let { throw it }
            return handshakeResult
        }

        override fun removePeer(peerID: String) {
            removePeerCalls += 1
        }
    }

    @Before
    fun setup() {
        fakeEncryptionService = FakeEncryptionService()
        mockDelegate = mock()
        
        securityManager = SecurityManager(fakeEncryptionService, myPeerID)
        securityManager.delegate = mockDelegate
    }

    @After
    fun tearDown() {
        if (::securityManager.isInitialized) {
            securityManager.shutdown()
        }
    }

    @Test
    fun `cleanup serializes timestamp traversal with concurrent packet tracking`() {
        assertCleanupSerializesWrites("messageTimestamps")
    }

    @Test
    fun `cleanup serializes timestamp traversal with concurrent handshake tracking`() {
        assertCleanupSerializesWrites("keyExchangeTimestamps")
    }

    private fun assertCleanupSerializesWrites(fieldName: String) {
        val allowWrite = CountDownLatch(1)
        val writeFinished = CountDownLatch(1)
        lateinit var timestamps: MutableMap<String, Long>
        val backing = object : LinkedHashMap<String, Long>() {
            override val entries: MutableSet<MutableMap.MutableEntry<String, Long>>
                get() {
                    val original = super.entries
                    return object : AbstractMutableSet<MutableMap.MutableEntry<String, Long>>() {
                        override val size get() = original.size
                        override fun add(element: MutableMap.MutableEntry<String, Long>) =
                            error("Not used")
                        override fun iterator(): MutableIterator<MutableMap.MutableEntry<String, Long>> {
                            val iterator = original.iterator()
                            var first = true
                            return object : MutableIterator<MutableMap.MutableEntry<String, Long>> {
                                override fun hasNext() = iterator.hasNext()
                                override fun remove() = iterator.remove()
                                override fun next(): MutableMap.MutableEntry<String, Long> {
                                    if (first) {
                                        first = false
                                        allowWrite.countDown()
                                        // A correct synchronized traversal blocks the writer. An
                                        // unguarded traversal deterministically exposes the CME.
                                        if (!Thread.holdsLock(timestamps)) {
                                            assertTrue(writeFinished.await(5, TimeUnit.SECONDS))
                                        }
                                    }
                                    return iterator.next()
                                }
                            }
                        }
                    }
                }
        }
        timestamps = Collections.synchronizedMap(backing)
        timestamps["expired-a"] = 1L
        timestamps["expired-b"] = 2L
        SecurityManager::class.java.getDeclaredField(fieldName).apply {
            isAccessible = true
            set(securityManager, timestamps)
        }
        val now = 10_000_000L
        val executor = Executors.newSingleThreadExecutor()
        val writer = executor.submit {
            check(allowWrite.await(5, TimeUnit.SECONDS))
            timestamps["fresh"] = now
            writeFinished.countDown()
        }
        try {
            securityManager.cleanupOldData(now)
            writer.get(5, TimeUnit.SECONDS)
            assertTrue(timestamps.keys == setOf("fresh"))
        } finally {
            allowWrite.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `validatePacket - rejects packet with missing signature`() {
        val packet = BitchatPacket(
            type = MessageType.MESSAGE.value,
            ttl = 10u,
            senderID = otherPeerID,
            payload = dummyPayload
        )
        packet.signature = null

        val result = securityManager.validatePacket(packet, otherPeerID)
        
        assertFalse("Packet without signature should be rejected", result)
    }

    @Test
    fun `verifySignature - verifies canonical packet with announced signing key`() {
        setupKnownPeer(otherPeerID, otherSigningKey)
        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.FILE_TRANSFER.value,
            senderID = MeshPacketUtils.hexStringToByteArray(otherPeerID),
            recipientID = MeshPacketUtils.hexStringToByteArray(myPeerID),
            timestamp = System.currentTimeMillis().toULong(),
            payload = dummyPayload,
            signature = validSignature,
            ttl = 10u
        )

        assertTrue(securityManager.verifySignature(packet, otherPeerID))
        assertTrue(fakeEncryptionService.lastVerifySignature.contentEquals(validSignature))
        assertTrue(fakeEncryptionService.lastVerifyData.contentEquals(packet.toBinaryDataForSigning()))
        assertTrue(fakeEncryptionService.lastVerifyKey.contentEquals(otherSigningKey))
    }

    @Test
    fun `verifySignature - rejects missing signature and unknown signing key`() {
        val unsigned = BitchatPacket(
            version = 1u,
            type = MessageType.FILE_TRANSFER.value,
            senderID = MeshPacketUtils.hexStringToByteArray(otherPeerID),
            recipientID = MeshPacketUtils.hexStringToByteArray(myPeerID),
            timestamp = System.currentTimeMillis().toULong(),
            payload = dummyPayload,
            ttl = 10u
        )
        assertFalse(securityManager.verifySignature(unsigned, otherPeerID))

        unsigned.signature = validSignature
        whenever(mockDelegate.getPeerInfo(otherPeerID)).thenReturn(null)
        assertFalse(securityManager.verifySignature(unsigned, otherPeerID))
    }

    @Test
    fun `validatePacket - rejects packet with invalid signature`() {
        setupKnownPeer(otherPeerID, otherSigningKey)
        
        val packet = BitchatPacket(
            type = MessageType.MESSAGE.value,
            ttl = 10u,
            senderID = otherPeerID,
            payload = dummyPayload
        )
        packet.signature = invalidSignature

        val result = securityManager.validatePacket(packet, otherPeerID)
        
        assertFalse("Packet with invalid signature should be rejected", result)
    }

    @Test
    fun `invalid packet does not poison duplicate detection for later valid packet`() {
        setupKnownPeer(otherPeerID, otherSigningKey)
        val packet = BitchatPacket(
            type = MessageType.MESSAGE.value,
            ttl = 10u,
            senderID = otherPeerID,
            payload = dummyPayload
        )
        packet.signature = invalidSignature
        assertFalse(securityManager.validatePacket(packet, otherPeerID))

        packet.signature = validSignature
        assertTrue(securityManager.validatePacket(packet, otherPeerID))
    }

    @Test
    fun `validatePacket - rejects packet from unknown peer (no key)`() {
        whenever(mockDelegate.getPeerInfo(unknownPeerID)).thenReturn(null)
        
        val packet = BitchatPacket(
            type = MessageType.MESSAGE.value,
            ttl = 10u,
            senderID = unknownPeerID,
            payload = dummyPayload
        )
        packet.signature = validSignature

        val result = securityManager.validatePacket(packet, unknownPeerID)
        
        assertFalse("Packet from unknown peer should be rejected (cannot verify signature)", result)
    }

    @Test
    fun `validatePacket - accepts packet with valid signature from known peer`() {
        setupKnownPeer(otherPeerID, otherSigningKey)
        
        val packet = BitchatPacket(
            type = MessageType.MESSAGE.value,
            ttl = 10u,
            senderID = otherPeerID,
            payload = dummyPayload
        )
        packet.signature = validSignature

        val result = securityManager.validatePacket(packet, otherPeerID)
        
        assertTrue("Valid signed packet from known peer should be accepted", result)
    }

    @Test
    fun `validatePacket rejects unsigned and invalidly signed LEAVE packets`() {
        setupKnownPeer(otherPeerID, otherSigningKey)

        val unsigned = BitchatPacket(
            type = MessageType.LEAVE.value,
            ttl = 7u,
            senderID = otherPeerID,
            payload = byteArrayOf()
        )
        assertFalse("Unsigned LEAVE must not evict or relay the claimed peer", securityManager.validatePacket(unsigned, otherPeerID))

        val invalid = BitchatPacket(
            type = MessageType.LEAVE.value,
            ttl = 7u,
            senderID = otherPeerID,
            payload = "forged".toByteArray()
        ).also { it.signature = invalidSignature }
        assertFalse("Bad LEAVE signature must be rejected", securityManager.validatePacket(invalid, otherPeerID))
    }

    @Test
    fun `validatePacket accepts signed LEAVE from known peer`() {
        setupKnownPeer(otherPeerID, otherSigningKey)
        val packet = BitchatPacket(
            type = MessageType.LEAVE.value,
            ttl = 7u,
            senderID = otherPeerID,
            payload = byteArrayOf()
        ).also { it.signature = validSignature }

        assertTrue("A valid signed LEAVE remains wire-compatible", securityManager.validatePacket(packet, otherPeerID))
        assertTrue(fakeEncryptionService.lastVerifyKey.contentEquals(otherSigningKey))
    }

    @Test
    fun `validatePacket rejects signed LEAVE outside replay window`() {
        setupKnownPeer(otherPeerID, otherSigningKey)
        val stale = BitchatPacket(
            type = MessageType.LEAVE.value,
            ttl = 7u,
            senderID = MeshPacketUtils.hexStringToByteArray(otherPeerID),
            timestamp = (System.currentTimeMillis() - 5 * 60 * 1_000L - 1).toULong(),
            payload = byteArrayOf()
        ).also { it.signature = validSignature }
        val future = BitchatPacket(
            type = MessageType.LEAVE.value,
            ttl = 7u,
            senderID = MeshPacketUtils.hexStringToByteArray(otherPeerID),
            timestamp = (System.currentTimeMillis() + 5 * 60 * 1_000L + 1_000).toULong(),
            payload = byteArrayOf()
        ).also { it.signature = validSignature }

        assertFalse("Captured LEAVE must expire even after replay-cache loss", securityManager.validatePacket(stale, otherPeerID))
        assertFalse("Future-dated LEAVE must not extend its replay lifetime", securityManager.validatePacket(future, otherPeerID))
    }

    @Test
    fun `validatePacket takes Cashu request and cancel only signed, fresh and from a known peer`() {
        for (type in listOf(MessageType.CASHU_REQUEST, MessageType.CASHU_CANCEL)) {
            fun packet(ageMs: Long, payload: String) = BitchatPacket(
                type = type.value,
                ttl = 7u,
                senderID = MeshPacketUtils.hexStringToByteArray(otherPeerID),
                timestamp = (System.currentTimeMillis() - ageMs).toULong(),
                payload = payload.toByteArray()
            )
            assertFalse("$type from a peer without a verified announcement", securityManager.validatePacket(packet(0, "a").also { it.signature = validSignature }, otherPeerID))
            setupKnownPeer(otherPeerID, otherSigningKey)
            assertFalse("unsigned $type", securityManager.validatePacket(packet(0, "b"), otherPeerID))
            assertFalse("badly signed $type", securityManager.validatePacket(packet(0, "c").also { it.signature = invalidSignature }, otherPeerID))
            assertFalse("stale $type", securityManager.validatePacket(packet(5 * 60 * 1_000L + 1, "d").also { it.signature = validSignature }, otherPeerID))
            val fresh = packet(0, "e").also { it.signature = validSignature }
            assertTrue("signed $type", securityManager.validatePacket(fresh, otherPeerID))
            assertFalse("$type twice", securityManager.validatePacket(fresh, otherPeerID))
            whenever(mockDelegate.getPeerInfo(otherPeerID)).thenReturn(null)
        }
    }

    private fun signedMessage(offsetMs: Long): BitchatPacket = BitchatPacket(
        type = MessageType.MESSAGE.value,
        ttl = 7u,
        senderID = MeshPacketUtils.hexStringToByteArray(otherPeerID),
        timestamp = (System.currentTimeMillis() + offsetMs).toULong(),
        payload = dummyPayload
    ).also { it.signature = validSignature }

    @Test
    fun `validatePacket rejects future-dated broadcast messages`() {
        setupKnownPeer(otherPeerID, otherSigningKey)

        // GossipSyncManager advertises the newest packets first, so a future-dated broadcast
        // takes a sync slot permanently and crowds real traffic out across the mesh.
        val future = signedMessage(AnnouncementIdentityValidator.MAX_CLOCK_SKEW_MS + 60_000L)

        assertFalse(
            "A signed but future-dated MESSAGE must not be admitted",
            securityManager.validatePacket(future, otherPeerID)
        )
    }

    @Test
    fun `validatePacket admits messages inside the announcement clock-skew allowance`() {
        setupKnownPeer(otherPeerID, otherSigningKey)

        // A peer skewed further than this cannot get its ANNOUNCE accepted either, so the bound
        // must not be tighter than the one that admits the peer in the first place.
        val skewed = signedMessage(AnnouncementIdentityValidator.MAX_CLOCK_SKEW_MS - 60_000L)

        assertTrue(
            "A tolerable forward clock skew must still deliver",
            securityManager.validatePacket(skewed, otherPeerID)
        )
    }

    @Test
    fun `validatePacket still admits old messages for store and forward`() {
        setupKnownPeer(otherPeerID, otherSigningKey)

        // StoreForward caches for 12 hours; bounding the past would silently drop that replay.
        val old = signedMessage(-6 * 60 * 60 * 1_000L)

        assertTrue(
            "Store-and-forward replay must keep working",
            securityManager.validatePacket(old, otherPeerID)
        )
    }

    @Test
    fun `validatePacket rejects future-dated packets of every relayed type`() {
        setupKnownPeer(otherPeerID, otherSigningKey)

        val futureOffset = AnnouncementIdentityValidator.MAX_CLOCK_SKEW_MS + 60_000L
        listOf(
            MessageType.MESSAGE,
            MessageType.FILE_TRANSFER,
            MessageType.VOICE_FRAME,
            MessageType.FRAGMENT
        ).forEach { type ->
            val packet = BitchatPacket(
                type = type.value,
                ttl = 7u,
                senderID = MeshPacketUtils.hexStringToByteArray(otherPeerID),
                timestamp = (System.currentTimeMillis() + futureOffset).toULong(),
                payload = dummyPayload
            ).also { it.signature = validSignature }

            assertFalse(
                "${type.name} must not be admitted with a future timestamp",
                securityManager.validatePacket(packet, otherPeerID)
            )
        }
    }

    @Test
    fun `validatePacket - accepts ANNOUNCE packet from unknown peer (extracts key)`() {
        val announcement = IdentityAnnouncement(
            nickname = "New User",
            noisePublicKey = otherNoiseKey,
            signingPublicKey = otherSigningKey
        )
        val payload = announcement.encode()!!
        
        val packet = BitchatPacket(
            type = MessageType.ANNOUNCE.value,
            ttl = 10u,
            senderID = unknownPeerID,
            payload = payload
        )
        packet.signature = validSignature

        whenever(mockDelegate.getPeerInfo(unknownPeerID)).thenReturn(null)
        
        val result = securityManager.validatePacket(packet, unknownPeerID)
        
        assertTrue("ANNOUNCE from unknown peer should be accepted (key extracted from payload)", result)
        // Verify we used the correct key
        assertTrue("Should have used extracted key for verification", 
            fakeEncryptionService.lastVerifyKey.contentEquals(otherSigningKey))
    }

    @Test
    fun `validatePacket - rejects ANNOUNCE packet with invalid signature`() {
        val announcement = IdentityAnnouncement(
            nickname = "New User",
            noisePublicKey = otherNoiseKey,
            signingPublicKey = otherSigningKey
        )
        val payload = announcement.encode()!!
        
        val packet = BitchatPacket(
            type = MessageType.ANNOUNCE.value,
            ttl = 10u,
            senderID = unknownPeerID,
            payload = payload
        )
        packet.signature = invalidSignature

        val result = securityManager.validatePacket(packet, unknownPeerID)
        
        assertFalse("ANNOUNCE with invalid signature should be rejected", result)
    }
    
    @Test
    fun `validatePacket - rejects ANNOUNCE packet with malformed payload`() {
        val packet = BitchatPacket(
            type = MessageType.ANNOUNCE.value,
            ttl = 10u,
            senderID = unknownPeerID,
            payload = byteArrayOf(0x00, 0x01, 0x02)
        )
        packet.signature = validSignature

        val result = securityManager.validatePacket(packet, unknownPeerID)
        
        assertFalse("ANNOUNCE with malformed payload should be rejected (cannot extract key)", result)
    }

    @Test
    fun `validatePacket rejects self-signed announce whose Noise key derives another sender ID`() {
        val attackerNoiseKey = ByteArray(32) { 0x6B }
        val announcement = IdentityAnnouncement("Attacker", attackerNoiseKey, otherSigningKey)
        val packet = BitchatPacket(
            type = MessageType.ANNOUNCE.value,
            ttl = 7u,
            senderID = unknownPeerID,
            payload = announcement.encode()!!
        ).also { it.signature = validSignature }

        assertFalse(securityManager.validatePacket(packet, unknownPeerID))
    }

    @Test
    fun `validatePacket rejects announce packet under a different routed sender`() {
        val announcement = IdentityAnnouncement("Peer", otherNoiseKey, otherSigningKey)
        val packet = BitchatPacket(
            type = MessageType.ANNOUNCE.value,
            ttl = 7u,
            senderID = unknownPeerID,
            payload = announcement.encode()!!
        ).also { it.signature = validSignature }

        assertFalse(securityManager.validatePacket(packet, otherPeerID))
    }

    @Test
    fun `validatePacket rejects announce conflicting with persisted authenticated Ed key`() {
        whenever(mockDelegate.getAuthenticatedSigningKey(otherNoiseKey))
            .thenReturn(ByteArray(32) { 0x44 })
        val announcement = IdentityAnnouncement("Copied", otherNoiseKey, otherSigningKey)
        val packet = BitchatPacket(
            type = MessageType.ANNOUNCE.value,
            ttl = 7u,
            senderID = unknownPeerID,
            payload = announcement.encode()!!
        ).also { it.signature = validSignature }

        assertFalse(securityManager.validatePacket(packet, unknownPeerID))
    }

    @Test
    fun `validatePacket - ignores own packets`() {
        val packet = BitchatPacket(
            type = MessageType.MESSAGE.value,
            ttl = 10u,
            senderID = myPeerID,
            payload = dummyPayload
        )
        packet.signature = null

        val result = securityManager.validatePacket(packet, myPeerID)
        
        assertFalse("Own packets should return false (skipped)", result)
    }
    
    @Test
    fun `validatePacket - detects duplicates`() {
        setupKnownPeer(otherPeerID, otherSigningKey)
        
        val packet = BitchatPacket(
            type = MessageType.MESSAGE.value,
            ttl = 10u,
            senderID = otherPeerID,
            payload = dummyPayload
        )
        packet.signature = validSignature

        val result1 = securityManager.validatePacket(packet, otherPeerID)
        assertTrue("First packet should be accepted", result1)

        val result2 = securityManager.validatePacket(packet, otherPeerID)
        assertFalse("Duplicate packet should be rejected", result2)
    }

    @Test
    fun `validatePacket - handles ANNOUNCE duplicates correctly`() {
        val announcement = IdentityAnnouncement(
            nickname = "New User",
            noisePublicKey = otherNoiseKey,
            signingPublicKey = otherSigningKey
        )
        val payload = announcement.encode()!!
        
        // 1. Initial Announce (Fresh)
        val packet1 = BitchatPacket(
            type = MessageType.ANNOUNCE.value,
            ttl = com.bitchat.android.util.AppConstants.MESSAGE_TTL_HOPS, // 7u
            senderID = unknownPeerID,
            payload = payload
        )
        packet1.signature = validSignature
        
        whenever(mockDelegate.getPeerInfo(unknownPeerID)).thenReturn(null)

        assertTrue("First ANNOUNCE should be accepted", securityManager.validatePacket(packet1, unknownPeerID))
        
        // 2. Relayed Duplicate (Lower TTL)
        val packet2 = packet1.copy(ttl = (com.bitchat.android.util.AppConstants.MESSAGE_TTL_HOPS - 1u).toUByte())
        assertFalse("Relayed duplicate ANNOUNCE should be rejected", securityManager.validatePacket(packet2, unknownPeerID))
        
        // 3. Direct Duplicate (Max TTL)
        val packet3 = packet1.copy(ttl = com.bitchat.android.util.AppConstants.MESSAGE_TTL_HOPS)
        assertTrue("Fresh duplicate ANNOUNCE should be accepted", securityManager.validatePacket(packet3, unknownPeerID))
    }

    @Test
    fun `replacement message one sends response without evicting or falsely completing`() = runBlocking {
        val response = byteArrayOf(0x31, 0x32)
        fakeEncryptionService.handshakeResult = NoiseHandshakeProcessingResult(response, false)
        val routed = handshakePacket(byteArrayOf(0x01, 0x02, 0x03))

        val accepted = securityManager.handleNoiseHandshake(routed)

        assertTrue(accepted)
        assertTrue(fakeEncryptionService.removePeerCalls == 0)
        verify(mockDelegate).sendHandshakeResponse(otherPeerID, response)
        verify(mockDelegate, never()).onKeyExchangeCompleted(
            any(), any(), any(), anyOrNull(), anyOrNull()
        )
    }

    @Test
    fun `identity mismatch preserves peer and does not poison retry or completion`() = runBlocking {
        val routed = handshakePacket(byteArrayOf(0x41, 0x42, 0x43))
        fakeEncryptionService.handshakeError = NoiseSessionError.PeerIdentityMismatch(
            otherPeerID,
            "0000000000000000"
        )

        assertFalse(securityManager.handleNoiseHandshake(routed))
        assertTrue(fakeEncryptionService.removePeerCalls == 0)
        verify(mockDelegate, never()).sendHandshakeResponse(any(), any())
        verify(mockDelegate, never()).onKeyExchangeCompleted(
            any(), any(), any(), anyOrNull(), anyOrNull()
        )

        fakeEncryptionService.handshakeError = null
        fakeEncryptionService.handshakeResult = NoiseHandshakeProcessingResult(
            response = null,
            establishedNow = true,
            authenticatedRemoteStaticKey = otherNoiseKey,
            authenticatedSessionToken = sessionToken
        )
        assertTrue("Failed frames must not poison the processed-exchange cache", securityManager.handleNoiseHandshake(routed))
        assertTrue(fakeEncryptionService.handshakeCalls == 2)
        verify(mockDelegate).onKeyExchangeCompleted(
            otherPeerID,
            otherNoiseKey,
            sessionToken,
            "direct-link",
            "direct-link-token"
        )
    }

    @Test
    fun `completion callback fires only for the frame that establishes a bound session`() = runBlocking {
        fakeEncryptionService.handshakeResult = NoiseHandshakeProcessingResult(
            response = null,
            establishedNow = true,
            authenticatedRemoteStaticKey = otherNoiseKey,
            authenticatedSessionToken = sessionToken
        )
        val routed = handshakePacket(byteArrayOf(0x51, 0x52, 0x53))

        assertTrue(securityManager.handleNoiseHandshake(routed))

        verify(mockDelegate, times(1)).onKeyExchangeCompleted(
            otherPeerID,
            otherNoiseKey,
            sessionToken,
            "direct-link",
            "direct-link-token"
        )
        verify(mockDelegate, never()).sendHandshakeResponse(any(), any())
        assertTrue(fakeEncryptionService.removePeerCalls == 0)
    }

    @Test
    fun `relayed completion does not authenticate the relay as the peer link`() = runBlocking {
        fakeEncryptionService.handshakeResult = NoiseHandshakeProcessingResult(
            response = null,
            establishedNow = true,
            authenticatedRemoteStaticKey = otherNoiseKey,
            authenticatedSessionToken = sessionToken
        )
        val routed = handshakePacket(
            payload = byteArrayOf(0x61, 0x62, 0x63),
            ttl = 6u
        )

        assertTrue(securityManager.handleNoiseHandshake(routed))
        verify(mockDelegate).onKeyExchangeCompleted(
            otherPeerID,
            otherNoiseKey,
            sessionToken,
            null,
            null
        )
    }

    @Test
    fun `handshake dedup entries expire by time and allow delayed retry`() = runBlocking {
        val payload = byteArrayOf(0x71, 0x72, 0x73)
        val routed = handshakePacket(payload)

        assertTrue(securityManager.handleNoiseHandshake(routed))
        assertTrue(fakeEncryptionService.handshakeCalls == 1)

        assertFalse("Identical frame inside the dedup window must be dropped",
            securityManager.handleNoiseHandshake(routed))
        assertTrue(fakeEncryptionService.handshakeCalls == 1)

        securityManager.cleanupOldData(
            System.currentTimeMillis() +
                com.bitchat.android.util.AppConstants.Security.KEY_EXCHANGE_DEDUP_TIMEOUT_MS + 1_000
        )

        assertTrue("Expired dedup entries must not block a delayed retry",
            securityManager.handleNoiseHandshake(routed))
        assertTrue(fakeEncryptionService.handshakeCalls == 2)
    }

    private fun setupKnownPeer(peerID: String, signingKey: ByteArray) {
        val info = PeerInfo(
            id = peerID,
            nickname = "Test User",
            isConnected = true,
            isDirectConnection = true,
            noisePublicKey = ByteArray(32),
            signingPublicKey = signingKey,
            isVerifiedNickname = false,
            lastSeen = System.currentTimeMillis()
        )
        whenever(mockDelegate.getPeerInfo(peerID)).thenReturn(info)
    }

    private fun handshakePacket(payload: ByteArray, ttl: UByte = 7u): RoutedPacket {
        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.NOISE_HANDSHAKE.value,
            senderID = otherPeerID.hexToBytes(),
            recipientID = myPeerID.hexToBytes(),
            timestamp = System.currentTimeMillis().toULong(),
            payload = payload,
            ttl = ttl
        )
        return RoutedPacket(
            packet = packet,
            peerID = otherPeerID,
            relayAddress = "direct-link",
            ingressLinkID = "direct-link-token"
        )
    }

    private fun String.hexToBytes(): ByteArray =
        chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // Duplicate-detection identity.

    /**
     * Two distinct packets that agree on their first 64 bytes and share a
     * timestamp. The old key hashed only that prefix, with a 32-bit
     * `contentHashCode`, so these were "the same packet" and the second was
     * silently dropped.
     */
    private fun prefixSharingPair(): Pair<BitchatPacket, BitchatPacket> {
        val shared = ByteArray(64) { 0x7 }
        val first = BitchatPacket(
            version = 1u,
            type = MessageType.NOISE_ENCRYPTED.value,
            senderID = otherPeerID.hexToByteArrayForTest(),
            recipientID = myPeerID.hexToByteArrayForTest(),
            timestamp = 1_700_000_000_000uL,
            payload = shared + byteArrayOf(0x01, 0x02, 0x03),
            ttl = 7u
        )
        val second = first.copy(payload = shared + byteArrayOf(0x0A, 0x0B, 0x0C))
        return first to second
    }

    @Test
    fun `packets differing only past the first 64 bytes are not treated as duplicates`() {
        val (first, second) = prefixSharingPair()

        assertTrue(securityManager.validatePacket(first, otherPeerID))
        assertTrue(
            "A distinct packet must not be dropped as a duplicate",
            securityManager.validatePacket(second, otherPeerID)
        )
    }

    @Test
    fun `a genuine replay of the same packet is still rejected`() {
        // The other half: strengthening the identity must not weaken replay
        // protection, which is the reason this cache exists.
        val (first, _) = prefixSharingPair()

        assertTrue(securityManager.validatePacket(first, otherPeerID))
        assertFalse(
            "The identical packet must still be caught",
            securityManager.validatePacket(first, otherPeerID)
        )
    }

    @Test
    fun `the same packet from two different peers is tracked separately`() {
        // Peer scoping is deliberately kept: PacketIdUtil covers the packet's
        // own senderID, which is not the peer it was received from once a
        // packet has been relayed.
        val (first, _) = prefixSharingPair()

        assertTrue(securityManager.validatePacket(first, otherPeerID))
        assertTrue(securityManager.validatePacket(first, unknownPeerID))
    }

    @Test
    fun `video frame dedup drops duplicates without letting forged frames poison the sequence window`() {
        whenever(mockDelegate.getPeerInfo(otherPeerID)).thenReturn(
            PeerInfo(
                id = otherPeerID,
                nickname = "peer",
                isConnected = true,
                isDirectConnection = true,
                noisePublicKey = otherNoiseKey,
                signingPublicKey = otherSigningKey,
                isVerifiedNickname = true,
                lastSeen = System.currentTimeMillis()
            )
        )
        val payload = ByteArray(14).apply {
            for (i in 0 until 8) this[i] = (i + 1).toByte()
            this[8] = 0x00
            this[9] = 0x05 // seq 5
            this[10] = 0x04 // CANCELED
        }
        val forged = BitchatPacket(
            version = 1u,
            type = MessageType.VIDEO_FRAME.value,
            senderID = otherPeerID.hexToByteArrayForTest(),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = 1_700_000_000_000uL,
            payload = payload,
            signature = invalidSignature,
            ttl = 7u
        )
        val genuine = forged.copy(signature = validSignature)

        assertFalse("forged VIDEO_FRAME must be rejected", securityManager.validatePacket(forged, otherPeerID))
        assertTrue("genuine VIDEO_FRAME with same seq must still be accepted", securityManager.validatePacket(genuine, otherPeerID))
        assertFalse("duplicate genuine VIDEO_FRAME must be dropped", securityManager.validatePacket(genuine, otherPeerID))
    }

    @Test
    fun `validatePacket accepts 2h historical TTL-0 announce and verifies departed sender broadcast message`() {
        val nowMs = 1_700_000_000_000L
        securityManager.clockMs = { nowMs }
        val twoHoursMs = 2 * 60 * 60 * 1_000L
        val announcement = IdentityAnnouncement("Departed", otherNoiseKey, otherSigningKey)
        val syncAnnounce = BitchatPacket(
            version = 1u,
            type = MessageType.ANNOUNCE.value,
            senderID = unknownPeerID.hexToByteArrayForTest(),
            recipientID = com.bitchat.android.protocol.SpecialRecipients.BROADCAST,
            timestamp = (nowMs - twoHoursMs).toULong(),
            payload = announcement.encode()!!,
            signature = validSignature,
            ttl = com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS
        )
        whenever(mockDelegate.getPeerInfo(unknownPeerID)).thenReturn(null)

        assertTrue(
            "TTL-0 historical sync announce within 6h must validate",
            securityManager.validatePacket(syncAnnounce, unknownPeerID)
        )
        // Non-zero TTL stale announce must still fail closed.
        assertFalse(
            "Relayed stale announce (>10m) must be rejected",
            securityManager.validatePacket(syncAnnounce.copy(ttl = 2u), unknownPeerID)
        )

        // Once historical key is stored offline, broadcast MESSAGE verifies while VOICE_FRAME stays rejected.
        val historicalInfo = PeerInfo(
            id = unknownPeerID,
            nickname = "Departed",
            isConnected = false,
            isDirectConnection = false,
            noisePublicKey = otherNoiseKey,
            signingPublicKey = otherSigningKey,
            isVerifiedNickname = true,
            lastSeen = nowMs - twoHoursMs
        )
        whenever(mockDelegate.getHistoricalPeerInfo(unknownPeerID)).thenReturn(historicalInfo)

        val broadcastMsg = BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = unknownPeerID.hexToByteArrayForTest(),
            recipientID = com.bitchat.android.protocol.SpecialRecipients.BROADCAST,
            timestamp = (nowMs - twoHoursMs).toULong(),
            payload = "old-public-msg".toByteArray(),
            signature = validSignature,
            ttl = com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS
        )
        assertTrue(securityManager.validatePacket(broadcastMsg, unknownPeerID))
        verify(mockDelegate).onHistoricalPeerMessageVerified(unknownPeerID)

        val voiceFrame = BitchatPacket(
            version = 1u,
            type = MessageType.VOICE_FRAME.value,
            senderID = unknownPeerID.hexToByteArrayForTest(),
            recipientID = com.bitchat.android.protocol.SpecialRecipients.BROADCAST,
            timestamp = nowMs.toULong(),
            payload = byteArrayOf(1, 2, 3),
            signature = validSignature,
            ttl = 1u
        )
        assertFalse(
            "Historical offline key must not validate live VOICE_FRAME packets",
            securityManager.validatePacket(voiceFrame, unknownPeerID)
        )
    }

    @Test
    fun `validatePacket allows authenticated persisted signing key to override conflicting stale historical peer`() {
        val nowMs = 1_700_000_000_000L
        securityManager.clockMs = { nowMs }
        val staleAttackerKey = ByteArray(32) { 0x7A }
        val staleHistorical = PeerInfo(
            id = unknownPeerID,
            nickname = "Spoofed",
            isConnected = false,
            isDirectConnection = false,
            noisePublicKey = otherNoiseKey,
            signingPublicKey = staleAttackerKey,
            isVerifiedNickname = true,
            lastSeen = nowMs - 60_000L
        )
        whenever(mockDelegate.getPeerInfo(unknownPeerID)).thenReturn(null)
        whenever(mockDelegate.getHistoricalPeerInfo(unknownPeerID)).thenReturn(staleHistorical)
        whenever(mockDelegate.getAuthenticatedSigningKey(otherNoiseKey)).thenReturn(otherSigningKey)

        val realAnnouncement = IdentityAnnouncement("RealPeer", otherNoiseKey, otherSigningKey)
        val realAnnouncePacket = BitchatPacket(
            version = 1u,
            type = MessageType.ANNOUNCE.value,
            senderID = unknownPeerID.hexToByteArrayForTest(),
            recipientID = com.bitchat.android.protocol.SpecialRecipients.BROADCAST,
            timestamp = nowMs.toULong(),
            payload = realAnnouncement.encode()!!,
            signature = validSignature,
            ttl = 7u
        )

        assertTrue(
            "Authenticated Noise PEER_STATE signing key must supersede stale historicalPeers entry",
            securityManager.validatePacket(realAnnouncePacket, unknownPeerID)
        )
    }

    private fun String.hexToByteArrayForTest(): ByteArray =
        chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
