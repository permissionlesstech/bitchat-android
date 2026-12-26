package com.bitchat.android.bridge

import android.app.Application
import android.os.Build
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.BridgeOutboundPolicy
import com.bitchat.android.mesh.UnifiedMeshService
import com.bitchat.android.model.MeshMessageIdentity
import com.bitchat.android.model.NostrCarrierPacket
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.model.PeerInfo
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.service.MeshServiceHolder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class BridgeRuntimePanicLifecycleTest {

    private lateinit var application: Application
    private lateinit var runtime: BridgeRuntime
    private val constructionStubs = mutableListOf<MockedConstruction<*>>()
    private val syntheticCell = "u4pruy"
    private val syntheticGatewayPeer = "2222333344445555"
    private val syntheticBridgePeer = "6666777788889999"

    @Before
    fun setUp() {
        application = RuntimeEnvironment.getApplication()
        AppStateStore.clear()
        MeshServiceHolder.clear()
        runtime = BridgeRuntime.getInstance(application)
        runtime.start()
        runBlocking {
            runtime.wipe()
            runtime.resumeAfterPanic()
            runtime.snapshotDiagnostics()
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            runtime.wipe()
            runtime.resumeAfterPanic()
            runtime.snapshotDiagnostics()
        }
        MeshServiceHolder.clear()
        constructionStubs.forEach { it.close() }
        constructionStubs.clear()
        AppStateStore.clear()
    }

    @Test
    fun `passive gateway and bridge reception plus offline uplink work after panic resume while enabled stays false`(): Unit =
        runBlocking {
            val mockUnified = installMockUnifiedMeshWithGatewayPeer()

            // Full 3-phase panic lifecycle
            runtime.suspendForPanic()
            assertTrue(runtime.wipe())
            runtime.resumeAfterPanic()

            // Post-panic invariants: switch stays OFF, outbound policy stays DENIED, capabilities NONE.
            assertFalse(runtime.uiState.value.enabled)
            assertEquals(BridgeOutboundPolicy.DENIED, runtime.captureOutboundPolicy())
            assertEquals(PeerCapabilities.NONE, runtime.runtimeCapabilities())
            assertNull(runtime.advertisedBridgeCell())

            val before = runtime.snapshotDiagnostics().telemetry

            // 1. Passive FROM_BRIDGE downlink carrier is accepted and injected into #mesh.
            val remoteBridgeIdentity = NostrIdentity.fromSeed("synthetic-bridge-post-panic-sender")
            val bridgeEvent = NostrProtocol.createBridgeMeshEvent(
                content = "post-panic bridged hello",
                cell = syntheticCell,
                senderIdentity = remoteBridgeIdentity,
                nickname = "alice",
                meshSenderId = "aaaa1111bbbb2222",
                meshTimestampMs = System.currentTimeMillis()
            )
            val fromBridgeCarrier = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(
                    NostrCarrierPacket.Direction.FROM_BRIDGE,
                    syntheticCell,
                    bridgeEvent
                )
            )
            assertTrue(
                runtime.onNostrCarrier(
                    payload = fromBridgeCarrier.encode(),
                    fromPeerID = syntheticBridgePeer,
                    directedToUs = false
                )
            )

            // 2. Passive FROM_GATEWAY downlink carrier is accepted and processed.
            val remoteGatewayIdentity = NostrIdentity.fromSeed("synthetic-gateway-post-panic-sender")
            val gatewayEvent = NostrProtocol.createEphemeralGeohashEvent(
                content = "post-panic gateway hello",
                geohash = syntheticCell,
                senderIdentity = remoteGatewayIdentity,
                nickname = "bob"
            )
            val fromGatewayCarrier = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(
                    NostrCarrierPacket.Direction.FROM_GATEWAY,
                    syntheticCell,
                    gatewayEvent
                )
            )
            assertTrue(
                runtime.onNostrCarrier(
                    payload = fromGatewayCarrier.encode(),
                    fromPeerID = syntheticGatewayPeer,
                    directedToUs = false
                )
            )

            // 3. Offline mesh-only gateway uplink works after panic resume while switch is OFF.
            val localUplinkIdentity = NostrIdentity.fromSeed("synthetic-local-post-panic-uplink")
            val uplinkEvent = NostrProtocol.createEphemeralGeohashEvent(
                content = "post-panic offline uplink",
                geohash = syntheticCell,
                senderIdentity = localUplinkIdentity,
                nickname = "anon"
            )
            runtime.uplinkGeohashViaMesh(uplinkEvent, syntheticCell)

            // 4. Radio deduplication works after panic resume: an already-authenticated radio
            // message suppresses a later bridged alias carrying its stable ID hint.
            val radioSenderId = "cccc3333dddd4444"
            val radioTimestampMs = System.currentTimeMillis()
            val radioContent = "post-panic radio original"
            val stableRadioId = MeshMessageIdentity.stableID(
                radioSenderId,
                radioTimestampMs,
                radioContent
            )
            runtime.onAuthenticatedRadioMessage(stableRadioId)
            val duplicateBridgedEvent = NostrProtocol.createBridgeMeshEvent(
                content = radioContent,
                cell = syntheticCell,
                senderIdentity = remoteBridgeIdentity,
                nickname = "carol",
                meshSenderId = radioSenderId,
                meshTimestampMs = radioTimestampMs
            )
            val duplicateCarrier = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(
                    NostrCarrierPacket.Direction.FROM_BRIDGE,
                    syntheticCell,
                    duplicateBridgedEvent
                )
            )
            assertTrue(
                runtime.onNostrCarrier(
                    payload = duplicateCarrier.encode(),
                    fromPeerID = syntheticBridgePeer,
                    directedToUs = false
                )
            )

            // 5. Outgoing public #mesh messages are NOT bridged while the switch stays OFF.
            runtime.onOutgoingPublicMeshMessage(
                content = "local only mesh msg",
                senderPeerID = "eeee5555ffff6666",
                timestampMs = System.currentTimeMillis(),
                nickname = "local",
                policyAtSend = BridgeOutboundPolicy.ALLOWED
            )

            // Drain serialDispatcher deterministically across all yielded carrier steps.
            repeat(5) { runtime.snapshotDiagnostics() }
            val after = runtime.snapshotDiagnostics()
            assertFalse(after.enabled)
            assertEquals(before.bridgeDownlinksReceived + 2, after.telemetry.bridgeDownlinksReceived)
            assertEquals(before.gatewayDownlinksReceived + 1, after.telemetry.gatewayDownlinksReceived)
            assertEquals(before.gatewayUplinksSent + 1, after.telemetry.gatewayUplinksSent)
            assertEquals(before.bridgeUplinksSent, after.telemetry.bridgeUplinksSent)

            // Bridged message landed in #mesh timeline; radio-deduped alias did NOT.
            assertTrue(AppStateStore.hasPublicMessageById(bridgeEvent.id))
            assertFalse(AppStateStore.hasPublicMessageById(duplicateBridgedEvent.id))

            // Offline gateway uplink actually transmitted TO_GATEWAY to the gateway peer.
            verify(mockUnified, times(1)).sendNostrCarrier(any(), eq(syntheticGatewayPeer))
        }

    @Test
    fun `suspendForPanic drains in-flight bridge work before timeline clear and blocks traffic until resumeAfterPanic`(): Unit =
        runBlocking {
            val mockUnified = installMockUnifiedMeshWithGatewayPeer()
            val remoteIdentity = NostrIdentity.fromSeed("synthetic-pre-panic-inflight-sender")

            // Enqueue a pre-panic bridged message right before panic starts.
            val prePanicEvent = NostrProtocol.createBridgeMeshEvent(
                content = "pre-panic in-flight message",
                cell = syntheticCell,
                senderIdentity = remoteIdentity,
                nickname = "alice"
            )
            val prePanicCarrier = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(
                    NostrCarrierPacket.Direction.FROM_BRIDGE,
                    syntheticCell,
                    prePanicEvent
                )
            )
            assertTrue(
                runtime.onNostrCarrier(
                    payload = prePanicCarrier.encode(),
                    fromPeerID = syntheticBridgePeer,
                    directedToUs = false
                )
            )

            // Phase 1: suspendForPanic drains serialDispatcher BEFORE AppStateStore.clear().
            runtime.suspendForPanic()
            AppStateStore.clear()

            // While suspended (before resumeAfterPanic), new carriers and uplinks are rejected.
            val duringPanicEvent = NostrProtocol.createBridgeMeshEvent(
                content = "during-panic message",
                cell = syntheticCell,
                senderIdentity = remoteIdentity,
                nickname = "alice"
            )
            val duringPanicCarrier = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(
                    NostrCarrierPacket.Direction.FROM_BRIDGE,
                    syntheticCell,
                    duringPanicEvent
                )
            )
            assertFalse(
                runtime.onNostrCarrier(
                    payload = duringPanicCarrier.encode(),
                    fromPeerID = syntheticBridgePeer,
                    directedToUs = false
                )
            )

            val uplinkEvent = NostrProtocol.createEphemeralGeohashEvent(
                content = "during-panic uplink",
                geohash = syntheticCell,
                senderIdentity = remoteIdentity
            )
            runtime.uplinkGeohashViaMesh(uplinkEvent, syntheticCell)

            // Phase 2: wipe without calling resumeAfterPanic (simulating failed DB wipe).
            assertTrue(runtime.wipe())
            val diagnostics = runtime.snapshotDiagnostics()

            // Neither pre-panic nor during-panic messages exist in the freshly cleared timeline.
            assertTrue(AppStateStore.publicMessages.value.isEmpty())
            assertFalse(AppStateStore.hasPublicMessageById(prePanicEvent.id))
            assertFalse(AppStateStore.hasPublicMessageById(duringPanicEvent.id))
            assertFalse(diagnostics.enabled)
            verify(mockUnified, times(0)).sendNostrCarrier(any(), any())

            // Still quiesced until resumeAfterPanic() is explicitly called.
            assertFalse(
                runtime.onNostrCarrier(
                    payload = duringPanicCarrier.encode(),
                    fromPeerID = syntheticBridgePeer,
                    directedToUs = false
                )
            )
        }

    @Test
    fun `verifyDirectedNostrCarrierForRelay enforces real Schnorr verification without local deposit or injection`(): Unit =
        runBlocking {
            val before = runtime.snapshotDiagnostics().telemetry
            val senderIdentity = NostrIdentity.fromSeed("synthetic-directed-relay-sender")

            val validGatewayEvent = NostrProtocol.createEphemeralGeohashEvent(
                content = "valid directed gateway uplink",
                geohash = syntheticCell,
                senderIdentity = senderIdentity,
                nickname = "alice"
            )
            val validToGateway = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(
                    NostrCarrierPacket.Direction.TO_GATEWAY,
                    syntheticCell,
                    validGatewayEvent
                )
            )
            val forgedToGateway = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(
                    NostrCarrierPacket.Direction.TO_GATEWAY,
                    syntheticCell,
                    validGatewayEvent.copy(sig = "00".repeat(64))
                )
            )

            val validBridgeEvent = NostrProtocol.createBridgeMeshEvent(
                content = "valid directed bridge uplink",
                cell = syntheticCell,
                senderIdentity = senderIdentity,
                nickname = "alice"
            )
            val validToBridge = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(
                    NostrCarrierPacket.Direction.TO_BRIDGE,
                    syntheticCell,
                    validBridgeEvent
                )
            )
            val forgedToBridge = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(
                    NostrCarrierPacket.Direction.TO_BRIDGE,
                    syntheticCell,
                    validBridgeEvent.copy(sig = "00".repeat(64))
                )
            )
            val broadcastDirection = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(
                    NostrCarrierPacket.Direction.FROM_BRIDGE,
                    syntheticCell,
                    validBridgeEvent
                )
            )

            // Valid signed directed carriers pass relay verification once even while Mesh Bridge is OFF.
            assertTrue(runtime.verifyDirectedNostrCarrierForRelay(validToGateway.encode(), syntheticGatewayPeer))
            assertTrue(runtime.verifyDirectedNostrCarrierForRelay(validToBridge.encode(), syntheticBridgePeer))

            // Replaying the same valid directed carriers fails closed (prevents replay amplification).
            assertFalse(runtime.verifyDirectedNostrCarrierForRelay(validToGateway.encode(), syntheticGatewayPeer))
            assertFalse(runtime.verifyDirectedNostrCarrierForRelay(validToBridge.encode(), syntheticBridgePeer))

            // Forged signatures and non-directed carriers fail closed.
            assertFalse(runtime.verifyDirectedNostrCarrierForRelay(forgedToGateway.encode(), syntheticGatewayPeer))
            assertFalse(runtime.verifyDirectedNostrCarrierForRelay(forgedToBridge.encode(), syntheticBridgePeer))
            assertFalse(runtime.verifyDirectedNostrCarrierForRelay(broadcastDirection.encode(), syntheticBridgePeer))

            val after = runtime.snapshotDiagnostics().telemetry
            // Relay verification must NOT deposit, accept, or inject locally.
            assertEquals(before.gatewayUplinksAccepted, after.gatewayUplinksAccepted)
            assertEquals(before.bridgeUplinksAccepted, after.bridgeUplinksAccepted)
            assertFalse(AppStateStore.hasPublicMessageById(validBridgeEvent.id))
        }

    private fun installMockUnifiedMeshWithGatewayPeer(): UnifiedMeshService {
        constructionStubs += Mockito.mockConstruction(BluetoothMeshService::class.java) { mock, _ ->
            whenever(mock.isReusable()).thenReturn(true)
        }
        constructionStubs += Mockito.mockConstruction(UnifiedMeshService::class.java) { mock, _ ->
            whenever(mock.getPeerNicknames()).thenReturn(mapOf(syntheticGatewayPeer to "gw-peer"))
            whenever(mock.getPeerInfo(syntheticGatewayPeer)).thenReturn(
                PeerInfo(
                    id = syntheticGatewayPeer,
                    nickname = "gw-peer",
                    isConnected = true,
                    isDirectConnection = true,
                    noisePublicKey = ByteArray(32) { 0x11 },
                    signingPublicKey = ByteArray(32) { 0x22 },
                    isVerifiedNickname = true,
                    hasVerifiedAnnouncement = true,
                    lastSeen = System.currentTimeMillis(),
                    capabilities = PeerCapabilities.GATEWAY
                )
            )
            whenever(mock.sendNostrCarrier(any(), eq(syntheticGatewayPeer))).thenReturn(true)
        }
        return MeshServiceHolder.getUnifiedOrCreate(application)
    }
}
