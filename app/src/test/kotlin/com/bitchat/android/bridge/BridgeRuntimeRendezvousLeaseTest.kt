package com.bitchat.android.bridge

import android.os.Build
import com.bitchat.android.nostr.NostrRelayManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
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
}
