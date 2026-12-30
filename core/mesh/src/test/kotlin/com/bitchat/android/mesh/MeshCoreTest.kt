package com.bitchat.android.mesh

import android.app.Application
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.service.TransportBridgeService
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.sync.GossipSyncManager
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.dataFromHexString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * What the shared mesh engine puts on its own transport, what it hands to the others, and what it
 * remembers for gossip. Every transport runs on this engine, so these are their common behavior.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MeshCoreTest {

    private val transport = FakeTransport("TEST")
    private val otherTransport = RecordingLayer()
    private val gossip = mock<GossipSyncManager>()
    private val encryption = mock<EncryptionService>()
    private val delegate = mock<MeshDelegate>()

    @Before
    fun setUp() {
        AppStateStore.clear()
        TransportBridgeService.register("OTHER", otherTransport)
        whenever(encryption.getIdentityFingerprint()).thenReturn("f".repeat(64))
        whenever(encryption.getStaticPublicKey()).thenReturn(ByteArray(32) { 1 })
        whenever(encryption.getSigningPublicKey()).thenReturn(ByteArray(32) { 2 })
        whenever(encryption.signData(any())).thenReturn(ByteArray(64) { 3 })
        whenever(encryption.encrypt(any(), anyString())).thenAnswer {
            byteArrayOf(0x7f) + it.getArgument<ByteArray>(0)
        }
        whenever(delegate.getNickname()).thenReturn("delegate-name")
    }

    @After
    fun tearDown() {
        TransportBridgeService.unregister("OTHER")
        AppStateStore.clear()
    }

    @Test
    fun `a public message is signed, sent, bridged and kept for gossip`() = withCore { core ->
        core.sendMessage("hello", timestampMs = 1_234L)

        val sent = transport.broadcasts.single().packet
        assertEquals(MessageType.MESSAGE.value, sent.type)
        assertEquals(1_234uL, sent.timestamp)
        assertEquals("hello", sent.payload.toString(Charsets.UTF_8))
        assertArrayEquals(ME.dataFromHexString(), sent.senderID)
        assertArrayEquals(SpecialRecipients.BROADCAST, sent.recipientID)
        assertEquals(64, sent.signature?.size)
        assertEquals(TTL, sent.ttl)
        assertArrayEquals(sent.payload, otherTransport.broadcasts.single().packet.payload)
        verify(gossip).onPublicPacketSeen(sent)
    }

    @Test
    fun `an empty public message sends nothing`() = withCore { core ->
        core.sendMessage("")
        assertTrue(transport.broadcasts.isEmpty())
    }

    @Test
    fun `a packet that cannot be signed still leaves unsigned`() = withCore { core ->
        whenever(encryption.signData(any())).thenReturn(null)
        core.sendMessage("hello")
        assertNull(transport.broadcasts.single().packet.signature)
    }

    @Test
    fun `a public file travels as version 2 under the hash of its payload`() = withCore { core ->
        val file = BitchatFilePacket("photo.jpg", 3, "image/jpeg", byteArrayOf(1, 2, 3))
        core.sendFileBroadcast(file)

        val routed = transport.broadcasts.single()
        assertEquals(2u.toUByte(), routed.packet.version)
        assertEquals(MessageType.FILE_TRANSFER.value, routed.packet.type)
        assertEquals(MeshPacketUtils.sha256Hex(file.encode()!!), routed.transferId)
        verify(gossip).onPublicPacketSeen(routed.packet)
    }

    @Test
    fun `a private message needs a session and otherwise starts a handshake`() = withCore { core ->
        whenever(encryption.initiateHandshake(PEER, retryOnTimeout = true)).thenReturn(byteArrayOf(5))

        core.sendPrivateMessage("secret", PEER, "peer", "id-1")
        runCurrent()
        val handshake = transport.broadcasts.single().packet
        assertEquals(MessageType.NOISE_HANDSHAKE.value, handshake.type)
        assertArrayEquals(byteArrayOf(5), handshake.payload)
        assertArrayEquals(PEER.dataFromHexString(), handshake.recipientID)

        whenever(encryption.hasEstablishedSession(PEER)).thenReturn(true)
        core.sendPrivateMessage("secret", PEER, "peer", "id-1")
        val message = transport.broadcasts.last().packet
        assertEquals(MessageType.NOISE_ENCRYPTED.value, message.type)
        assertArrayEquals(PEER.dataFromHexString(), message.recipientID)
        assertEquals(64, message.signature?.size)
        verify(gossip, never()).onPublicPacketSeen(any())
    }

    @Test
    fun `group and carrier packets stay unsigned and gossip only when asked`() = withCore { core ->
        core.broadcastGroupMessage(byteArrayOf(1), recordForGossip = false)
        verify(gossip, never()).onPublicPacketSeen(any())
        core.broadcastGroupMessage(ByteArray(0x1_0000), recordForGossip = true)
        assertTrue(core.sendNostrCarrier(byteArrayOf(2)))
        assertTrue(core.sendNostrCarrier(byteArrayOf(3), PEER))
        assertFalse(core.sendNostrCarrier(byteArrayOf()))

        assertEquals(4, transport.broadcasts.size)
        assertTrue(transport.broadcasts.all { it.packet.signature == null })
        assertEquals(listOf(1, 2, 1, 1), transport.broadcasts.map { it.packet.version.toInt() })
        assertArrayEquals(PEER.dataFromHexString(), transport.broadcasts.last().packet.recipientID)
        verify(gossip, times(1)).onPublicPacketSeen(any())
    }

    @Test
    fun `a read receipt is retried unchanged and reported once accepted`() {
        val reported = mutableListOf<String>()
        withCore(MeshCore.Hooks(onReadReceiptSent = { reported += it })) { core ->
            core.sendReadReceipt("message-1", PEER, "me")
            advanceUntilIdle()

            assertEquals(3, transport.broadcasts.size)
            assertEquals(1, transport.broadcasts.map { it.packet }.distinct().size)
            assertEquals(listOf("message-1"), reported)
        }
    }

    @Test
    fun `a read receipt nobody accepted is not reported and an intercepted one is not sent`() {
        val reported = mutableListOf<String>()
        val hooks = MeshCore.Hooks(
            onReadReceiptSent = { reported += it },
            readReceiptInterceptor = { messageID, _ -> messageID == "geohash" }
        )
        withCore(hooks) { core ->
            transport.accepts = false
            otherTransport.accepts = false
            core.sendReadReceipt("lost", PEER, "me")
            advanceUntilIdle()
            assertEquals(3, transport.broadcasts.size)

            core.sendReadReceipt("geohash", PEER, "me")
            advanceUntilIdle()
            assertEquals(3, transport.broadcasts.size)
            assertTrue(reported.isEmpty())
        }
    }

    @Test
    fun `an announcement names this peer and is kept for gossip`() = withCore { core ->
        core.delegate = delegate
        core.sendBroadcastAnnounce()

        val packet = transport.broadcasts.single().packet
        val announcement = IdentityAnnouncement.decode(packet.payload)!!
        assertEquals("delegate-name", announcement.nickname)
        assertArrayEquals(ByteArray(32) { 1 }, announcement.noisePublicKey)
        assertArrayEquals(ByteArray(32) { 2 }, announcement.signingPublicKey)
        verify(gossip).onPublicPacketSeen(packet)
    }

    @Test
    fun `the announced nickname prefers the provider and falls back to the peer ID`() {
        withCore(MeshCore.Hooks(announcementNicknameProvider = { "provided" })) { core ->
            core.delegate = delegate
            core.sendBroadcastAnnounce()
            assertEquals("provided", lastAnnouncement().nickname)
        }
        withCore { core ->
            core.sendBroadcastAnnounce()
            assertEquals(ME, lastAnnouncement().nickname)
        }
    }

    @Test
    fun `linked peers are advertised and a dropped link is withdrawn`() = withCore { core ->
        core.addOrUpdatePeer(PEER, "peer")
        core.setDirectConnection(PEER, true)
        assertEquals(setOf(PEER), AppStateStore.directPeers.value)
        assertTrue(core.getPeerInfo(PEER)!!.isDirectConnection)
        core.sendBroadcastAnnounce()
        val withNeighbor = transport.broadcasts.last().packet.payload.size

        core.setDirectConnection(PEER, false)
        assertTrue(AppStateStore.directPeers.value.isEmpty())
        core.sendBroadcastAnnounce()
        assertTrue(transport.broadcasts.last().packet.payload.size < withNeighbor)
    }

    @Test
    fun `a peer is announced to once`() = withCore { core ->
        core.addOrUpdatePeer(PEER, "peer")
        core.sendAnnouncementToPeer(PEER)
        core.sendAnnouncementToPeer(PEER)
        assertEquals(1, transport.broadcasts.size)
    }

    @Test
    fun `removing a peer forgets its session and announcement`() = withCore { core ->
        core.delegate = delegate
        core.addOrUpdatePeer(PEER, "peer")
        core.setDirectConnection(PEER, true)

        core.removePeer(PEER)

        verify(encryption).removePeer(PEER)
        verify(gossip).removeAnnouncementForPeer(PEER)
        verify(delegate, atLeastOnce()).didUpdatePeerList(emptyList())
        assertNull(core.getPeerInfo(PEER))
        assertTrue(AppStateStore.directPeers.value.isEmpty())
    }

    @Test
    fun `leaving sends the transport's farewell payload`() {
        withCore(MeshCore.Hooks(leavePayloadProvider = { byteArrayOf(9) })) { core ->
            core.sendLeaveAnnouncement()
            val packet = transport.broadcasts.single().packet
            assertEquals(MessageType.LEAVE.value, packet.type)
            assertArrayEquals(byteArrayOf(9), packet.payload)
        }
    }

    @Test
    fun `public live frames are signed and bridged and video has fewer hops`() = withCore { core ->
        core.sendVoiceFrame(null, byteArrayOf(1))
        core.sendVideoFrame(null, byteArrayOf(2))

        val (voice, video) = transport.broadcasts
        assertEquals(MessageType.VOICE_FRAME.value, voice.packet.type)
        assertEquals(TTL, voice.packet.ttl)
        assertEquals(MessageType.VIDEO_FRAME.value, video.packet.type)
        assertEquals(AppConstants.LIVE_VIDEO_TTL_HOPS, video.packet.ttl)
        assertTrue(transport.broadcasts.all { it.liveMedia && it.packet.signature != null })
        assertEquals(2, otherTransport.broadcasts.size)
        assertEquals(0, core.liveSendBacklog())
    }

    @Test
    fun `private live frames need a session and never leave a direct link`() = withCore { core ->
        core.sendVoiceFrame(PEER, byteArrayOf(1))
        assertTrue("no session", transport.broadcasts.isEmpty())

        whenever(encryption.hasEstablishedSession(PEER)).thenReturn(true)
        core.sendVoiceFrame(PEER, byteArrayOf(1))
        assertEquals(1, otherTransport.broadcasts.size)

        core.setDirectConnection(PEER, true)
        core.sendVoiceFrame(PEER, byteArrayOf(1))
        assertEquals(2, transport.broadcasts.size)
        assertEquals("a direct link keeps its own ciphertext", 1, otherTransport.broadcasts.size)
        assertTrue(transport.broadcasts.all { it.packet.signature == null })
    }

    @Test
    fun `panic wipes gossip, silences the core and lets nothing be recorded again`() = withCore { core ->
        core.delegate = delegate
        core.startCore()
        core.addOrUpdatePeer(PEER, "peer")

        core.stopForPanic()

        assertNull(core.delegate)
        verify(encryption).onHandshakeRecoveryRequired = null
        verify(encryption).onSessionEstablished = null
        verify(gossip).clear(wipeArchive = true)
        assertNull(core.getPeerInfo(PEER))
        core.sendMessage("late")
        verify(gossip, never()).onPublicPacketSeen(any())
        core.startCore()
        verify(gossip, never()).start()
    }

    @Test
    fun `a shared gossip manager is run by its owner`() = withCore { core ->
        assertNotNull(core.gossipSyncManager)
        core.startCore()
        core.stopCore()
        core.stopForPanic()
        verify(gossip, never()).start()
        verify(gossip, never()).stop()
    }

    @Test
    fun `the advertised capabilities are the ones this device serves`() {
        withCore(capabilities = PeerCapabilities.PRIVATE_MEDIA) { core ->
            core.sendBroadcastAnnounce()
            assertEquals(
                MeshBridgeTraffic.effectiveCapabilities(PeerCapabilities.PRIVATE_MEDIA),
                lastAnnouncement().capabilities
            )
        }
    }

    @Test
    fun noBridgeAfterControlWait() = withCore { core ->
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        transport.waitForControl = { entered.complete(Unit); resume.await() }
        whenever(encryption.hasEstablishedSession(PEER)).thenReturn(true)
        core.startCore()
        core.sendReadReceipt("mid-flight", PEER, "me")
        entered.await()
        core.terminate()
        resume.complete(Unit)
        advanceUntilIdle()
        assertEquals("bridged after termination", 0, otherTransport.reported.size)
    }

    @Test
    fun noInterceptorAfterTermination() {
        var intercepted = 0
        withCore(MeshCore.Hooks(readReceiptInterceptor = { _, _ -> intercepted++; true })) { core ->
            core.startCore()
            launch {
                core.sendReadReceipt("waiting", PEER, "me")
                assertEquals("not started", 0, intercepted)
                core.terminate()
            }
            advanceUntilIdle()
            assertEquals("intercepted after termination", 0, intercepted)
        }
    }

    @Test
    fun noBridgeAfterStopThenShutdown() = withCore { core ->
        core.startCore()
        core.sendLeaveAnnouncement()
        core.stopCore()
        core.shutdown()
        otherTransport.broadcasts.clear()
        transport.accepts = false
        core.sendAnnouncementToPeer(PEER)
        assertEquals("bridged after full shutdown", 0, otherTransport.broadcasts.size)
    }

    private fun lastAnnouncement() =
        IdentityAnnouncement.decode(transport.broadcasts.last().packet.payload)!!

    private fun withCore(
        hooks: MeshCore.Hooks = MeshCore.Hooks(),
        capabilities: PeerCapabilities = PeerCapabilities.LOCAL_SUPPORTED,
        body: suspend TestScope.(MeshCore) -> Unit
    ) = runTest(UnconfinedTestDispatcher()) {
        val scope = CoroutineScope(coroutineContext + Job())
        // The real one needs the Android key store.
        val identity = Mockito.mockConstruction(SecureIdentityStateManager::class.java)
        val core = MeshCore(
            context = RuntimeEnvironment.getApplication(),
            scope = scope,
            transport = transport,
            encryptionService = encryption,
            myPeerID = ME,
            maxTtl = TTL,
            sharedGossipManager = gossip,
            gossipConfigProvider = mock(),
            hooks = hooks,
            localCapabilities = capabilities
        )
        try {
            body(core)
        } finally {
            core.shutdown()
            scope.coroutineContext[Job]?.cancel()
            identity.close()
        }
    }

    private class FakeTransport(override val id: String) : MeshTransport {
        val broadcasts = mutableListOf<RoutedPacket>()
        var accepts = true

        override fun broadcastPacket(routed: RoutedPacket): Boolean {
            broadcasts += routed
            return accepts
        }

        var waitForControl: suspend () -> Unit = {}

        override suspend fun broadcastControlPacket(routed: RoutedPacket): Boolean {
            waitForControl()
            return broadcastPacket(routed)
        }

        override fun sendPacketToPeer(peerID: String, packet: BitchatPacket): Boolean = accepts
    }

    private class RecordingLayer : TransportBridgeService.TransportLayer {
        val broadcasts = mutableListOf<RoutedPacket>()
        var accepts = true

        override fun send(packet: RoutedPacket) {
            broadcasts += packet
        }

        val reported = mutableListOf<RoutedPacket>()

        override suspend fun sendAndReport(packet: RoutedPacket): Boolean {
            reported += packet
            return accepts
        }
    }

    private companion object {
        const val ME = "1111111111111111"
        const val PEER = "2222222222222222"
        val TTL: UByte = 7u
    }
}
