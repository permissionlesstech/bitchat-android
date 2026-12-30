package com.bitchat.android.mesh

import com.bitchat.android.service.TransportBridgeService
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.services.meshgraph.MeshGraphService
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.sync.GossipSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RuntimeEnvironment

/** A [MeshCore] between a fake transport, a second transport behind the bridge, and mocked crypto. */
abstract class MeshCoreTestRig {

    protected val transport = FakeTransport("TEST")
    protected val otherTransport = RecordingLayer()
    protected val gossip = mock<GossipSyncManager>()
    protected val encryption = mock<EncryptionService>()
    protected val delegate = mock<MeshDelegate>()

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
        MeshGraphService.resetForTesting()
    }

    protected fun withCore(
        hooks: MeshHooks = MeshHooks(),
        policy: MeshPolicy = MeshPolicy(),
        gossipSource: MeshGossipSource = MeshGossipSource.Shared(gossip),
        capabilities: PeerCapabilities = PeerCapabilities.LOCAL_SUPPORTED,
        body: suspend TestScope.(MeshCore) -> Unit
    ) = runTest(UnconfinedTestDispatcher()) {
        val scope = CoroutineScope(coroutineContext + Job())
        // The real one needs the Android key store.
        Mockito.mockConstruction(SecureIdentityStateManager::class.java).use {
            val core = MeshCore(
                context = RuntimeEnvironment.getApplication(),
                scope = scope,
                transport = transport,
                encryptionService = encryption,
                myPeerID = ME,
                maxTtl = TTL,
                gossip = gossipSource,
                hooks = hooks,
                policy = policy,
                localCapabilities = capabilities
            )
            try {
                body(core)
            } finally {
                core.shutdown()
                scope.coroutineContext[Job]?.cancel()
            }
        }
    }

    protected class FakeTransport(override val id: String) : MeshTransport {
        val broadcasts = mutableListOf<RoutedPacket>()
        var accepts = true
        override var isEnabled = true
        override var bridgesUnsentPackets = true

        override fun broadcastPacket(routed: RoutedPacket): Boolean {
            broadcasts += routed
            return accepts
        }

        var waitForControl: suspend () -> Unit = {}

        override suspend fun broadcastControlPacket(routed: RoutedPacket): Boolean {
            waitForControl()
            return broadcastPacket(routed)
        }

        var waitForBulk: suspend () -> Unit = {}

        override suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket): Boolean {
            waitForBulk()
            return accepts
        }

        override fun sendPacketToPeer(peerID: String, packet: BitchatPacket): Boolean = accepts
    }

    protected class RecordingLayer : TransportBridgeService.TransportLayer {
        val broadcasts = mutableListOf<RoutedPacket>()
        val reported = mutableListOf<RoutedPacket>()
        var accepts = true

        val unicasts = mutableListOf<BitchatPacket>()

        override fun sendToPeer(peerID: String, packet: BitchatPacket) {
            unicasts += packet
        }

        override fun send(packet: RoutedPacket) {
            broadcasts += packet
        }

        override suspend fun sendAndReport(packet: RoutedPacket): Boolean {
            reported += packet
            return accepts
        }
    }

    protected companion object {
        const val ME = "1111111111111111"
        const val PEER = "2222222222222222"
        val TTL: UByte = 7u
    }
}
