package com.bitchat.android.bridge

import android.os.Build
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.nostr.relay.NostrRelayManager
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class BridgeRuntimeRendezvousLeaseTest {

    private lateinit var mockRelayManager: NostrRelayManager
    private lateinit var runtime: BridgeRuntime

    @Before
    fun setUp() {
        mockRelayManager = mock()
        whenever(mockRelayManager.isConnected).thenReturn(MutableStateFlow(false))
        runtime = BridgeRuntime(
            context = RuntimeEnvironment.getApplication(),
            relayManagerProvider = { mockRelayManager }
        )
    }

    @After
    fun tearDown() {
        LiveLocationPrivacyGate.update(false)
        AppStateStore.clear()
        runBlocking {
            runtime.wipe()
        }
    }

    @Test
    fun `openRendezvousSubscription closes previous subscription before lease replacement and subscribes observeOnly`() =
        runBlocking {
            val firstRelays = listOf("wss://geo-shared.example", "wss://geo-dropped.example")
            val secondRelays = listOf("wss://geo-shared.example", "wss://geo-replacement.example")
            whenever(
                mockRelayManager.acquireGeohashRelayLease(
                    leaseKey = eq("mesh-bridge-rendezvous"),
                    geohashes = any(),
                    nRelays = any(),
                    includeDefaults = eq(false),
                    liveLocationToken = anyOrNull()
                )
            ).thenReturn(firstRelays, secondRelays, emptyList())

            runtime.setEnabled(true)
            runtime.snapshotDiagnostics()
            // First open for cell u4pruy
            runtime.updateLocationCell("u4pruy")
            // Force resubscribe for same cell (e.g. relay directory refresh or token change)
            runtime.updateLocationCell("u4pruy")
            // Force resubscribe when relay lookup returns empty -> must release old lease too
            runtime.updateLocationCell("u4pruy")

            val order = inOrder(mockRelayManager)
            // 1. Initial acquire + observeOnly subscription
            order.verify(mockRelayManager).acquireGeohashRelayLease(
                leaseKey = eq("mesh-bridge-rendezvous"),
                geohashes = any(),
                nRelays = any(),
                includeDefaults = eq(false),
                liveLocationToken = eq(null)
            )
            order.verify(mockRelayManager).subscribe(
                filter = any(),
                id = eq("mesh-bridge-rendezvous-1"),
                handler = any(),
                targetRelayUrls = eq(firstRelays),
                owner = eq("mesh-bridge"),
                liveLocationToken = eq(null),
                observeOnly = eq(true),
                onEose = anyOrNull()
            )

            // 2. Replacement MUST unsubscribe old ID BEFORE acquiring the updated lease
            order.verify(mockRelayManager).unsubscribe("mesh-bridge-rendezvous-1")
            order.verify(mockRelayManager).acquireGeohashRelayLease(
                leaseKey = eq("mesh-bridge-rendezvous"),
                geohashes = any(),
                nRelays = any(),
                includeDefaults = eq(false),
                liveLocationToken = eq(null)
            )
            order.verify(mockRelayManager).subscribe(
                filter = any(),
                id = eq("mesh-bridge-rendezvous-2"),
                handler = any(),
                targetRelayUrls = eq(secondRelays),
                owner = eq("mesh-bridge"),
                liveLocationToken = eq(null),
                observeOnly = eq(true),
                onEose = anyOrNull()
            )

            // 3. Empty relay resolution closes sub-2 and releases the stale lease
            order.verify(mockRelayManager).unsubscribe("mesh-bridge-rendezvous-2")
            order.verify(mockRelayManager).acquireGeohashRelayLease(
                leaseKey = eq("mesh-bridge-rendezvous"),
                geohashes = any(),
                nRelays = any(),
                includeDefaults = eq(false),
                liveLocationToken = eq(null)
            )
            order.verify(mockRelayManager).releaseRelayLease("mesh-bridge-rendezvous")
            Unit
        }

    @Test
    fun `early-return on revoked live token closes prior subscription and releases lease and suppresses advertisedBridgeCell and queued events`() =
        runBlocking {
            AppStateStore.clear()
            val leasedRelays = listOf("wss://geo-live.example")
            whenever(
                mockRelayManager.acquireGeohashRelayLease(
                    leaseKey = eq("mesh-bridge-rendezvous"),
                    geohashes = any(),
                    nRelays = any(),
                    includeDefaults = eq(false),
                    liveLocationToken = anyOrNull()
                )
            ).thenReturn(leasedRelays)

            val handlerCaptor = argumentCaptor<(NostrEvent) -> Unit>()
            runtime.setEnabled(true)
            runtime.snapshotDiagnostics()
            LiveLocationPrivacyGate.update(true)
            val liveToken = requireNotNull(LiveLocationPrivacyGate.captureToken())
            runtime.updateLocationCell("u4pruy", liveLocationToken = liveToken)

            assertEquals("u4pruy", runtime.advertisedBridgeCell())
            verify(mockRelayManager).subscribe(
                filter = any(),
                id = eq("mesh-bridge-rendezvous-1"),
                handler = handlerCaptor.capture(),
                targetRelayUrls = eq(leasedRelays),
                owner = eq("mesh-bridge"),
                liveLocationToken = eq(liveToken),
                observeOnly = eq(true),
                onEose = anyOrNull()
            )
            val rendezvousHandler = handlerCaptor.firstValue

            // Revoke live location: advertisedBridgeCell() MUST immediately return null even
            // before serialDispatcher runs onLiveLocationRevoked().
            LiveLocationPrivacyGate.update(false)
            assertNull(runtime.advertisedBridgeCell())

            // Any rendezvous event delivered via the revoked observeOnly handler must be dropped
            // and never injected into AppStateStore.
            val remoteIdentity = NostrIdentity.fromSeed("synthetic-revoked-rendezvous-sender")
            val revokedEvent = NostrProtocol.createBridgeMeshEvent(
                content = "must not inject after live location revocation",
                cell = "u4pruy",
                senderIdentity = remoteIdentity,
                nickname = "bob"
            )
            rendezvousHandler(revokedEvent)
            repeat(3) { runtime.snapshotDiagnostics() }
            assertFalse(AppStateStore.hasPublicMessageById(revokedEvent.id))

            // Triggering refreshRendezvous with the revoked token hits openRendezvousSubscription's
            // early return and MUST close the prior subscription and release the relay lease.
            runtime.updateLocationCell("u4pruy", liveLocationToken = liveToken)

            val order = inOrder(mockRelayManager)
            order.verify(mockRelayManager).subscribe(
                filter = any(),
                id = eq("mesh-bridge-rendezvous-1"),
                handler = any(),
                targetRelayUrls = eq(leasedRelays),
                owner = eq("mesh-bridge"),
                liveLocationToken = eq(liveToken),
                observeOnly = eq(true),
                onEose = anyOrNull()
            )
            order.verify(mockRelayManager).unsubscribe("mesh-bridge-rendezvous-1")
            order.verify(mockRelayManager, atLeastOnce()).releaseRelayLease("mesh-bridge-rendezvous")
            Unit
        }

    @Test
    fun `bounded observeOnly rendezvous channel handles burst fan-in without stalling runtime`() =
        runBlocking {
            AppStateStore.clear()
            val leasedRelays = listOf("wss://geo-burst.example")
            whenever(
                mockRelayManager.acquireGeohashRelayLease(
                    leaseKey = eq("mesh-bridge-rendezvous"),
                    geohashes = any(),
                    nRelays = any(),
                    includeDefaults = eq(false),
                    liveLocationToken = anyOrNull()
                )
            ).thenReturn(leasedRelays)

            val handlerCaptor = argumentCaptor<(NostrEvent) -> Unit>()
            runtime.setEnabled(true)
            runtime.snapshotDiagnostics()
            runtime.updateLocationCell("u4pruy", liveLocationToken = null)

            verify(mockRelayManager).subscribe(
                filter = any(),
                id = eq("mesh-bridge-rendezvous-1"),
                handler = handlerCaptor.capture(),
                targetRelayUrls = eq(leasedRelays),
                owner = eq("mesh-bridge"),
                liveLocationToken = eq(null),
                observeOnly = eq(true),
                onEose = anyOrNull()
            )
            val rendezvousHandler = handlerCaptor.firstValue
            val remoteIdentity = NostrIdentity.fromSeed("synthetic-burst-rendezvous-sender")

            // Synchronously flood past MAX_PENDING_RENDEZVOUS_EVENTS on the socket-callback path.
            val totalBurst = BridgeRuntime.MAX_PENDING_RENDEZVOUS_EVENTS + 40
            repeat(totalBurst) { i ->
                val event = NostrProtocol.createBridgePresenceEvent(
                    cell = "u4pruy",
                    senderIdentity = remoteIdentity,
                    createdAtSeconds = ((System.currentTimeMillis() / 1000L) - (i % 10)).toInt()
                )
                rendezvousHandler(event)
            }

            // Runtime control operations remain responsive and bounded consumer drains cleanly.
            val diagnostics = runtime.snapshotDiagnostics()
            assertTrue(diagnostics.enabled)
            assertEquals("u4pruy", diagnostics.activeCell)
            Unit
        }
}
