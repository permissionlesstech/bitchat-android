package com.bitchat.android.nostr

import android.app.Application
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NostrRelayBackgroundRecoveryRobolectricTest {

    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(dispatcher + SupervisorJob())
    private val fakeMonoMs = AtomicLong(10_000L)
    private val isBackground = MutableStateFlow(true)
    private val factory = FakeWebSocketFactory()

    @After
    fun tearDown() {
        NostrEventDeduplicator.getInstance().clear()
        NostrRelayManager.clearPendingGiftWraps()
        LiveLocationPrivacyGate.update(false)
        scope.cancel()
    }

    @Test
    fun `background-throttled relay wakes immediately when healthy alternative disconnects`() {
        val manager = newManager()
        val relays = NostrRelayManager.defaultRelays()
        val deadRelay = relays[0]
        val healthyRelays = relays.drop(1)

        manager.connect()
        dispatcher.scheduler.runCurrent()

        val healthyPairs = healthyRelays.map { url -> openRelay(url) }
        failRelayIntoBackgroundThrottle(deadRelay)

        // Confirm deadRelay is throttled past normal attempt-4 backoff while healthy relays are up
        factory.reset()
        advance(RelayReconnectPolicy.backoffMs(4) + 1L)
        assertFalse(
            "deadRelay should stay throttled while healthy alternatives are connected",
            factory.openedSinceReset.any { it.url == deadRelay }
        )

        // Drop all healthy alternatives -> deadRelay must wake immediately without waiting 15m
        factory.reset()
        healthyPairs.forEach { (ws, listener) ->
            listener.onFailure(ws, IOException("healthy relay lost"), null)
        }
        dispatcher.scheduler.runCurrent()

        assertTrue(
            "throttled relay must reconnect immediately when healthy alternatives disappear",
            factory.openedSinceReset.any { it.url == deadRelay }
        )
    }

    @Test
    fun `background-throttled relay wakes immediately when a new subscription targets it exclusively`() {
        val manager = newManager()
        val relays = NostrRelayManager.defaultRelays()
        val deadRelay = relays[0]
        val healthyRelay = relays[1]

        manager.connect()
        dispatcher.scheduler.runCurrent()

        openRelay(healthyRelay)
        failRelayIntoBackgroundThrottle(deadRelay)

        factory.reset()
        advance(RelayReconnectPolicy.backoffMs(4) + 1L)
        assertFalse(
            "deadRelay should stay throttled before sole-target subscription arrives",
            factory.openedSinceReset.any { it.url == deadRelay }
        )

        // Add a new subscription targeting ONLY deadRelay -> must wake immediately without waiting 15m
        factory.reset()
        manager.subscribe(
            filter = NostrFilter(kinds = listOf(NostrKind.TEXT_NOTE)),
            id = "sole-target-sub",
            handler = {},
            targetRelayUrls = listOf(deadRelay)
        )
        dispatcher.scheduler.runCurrent()

        assertTrue(
            "throttled relay must reconnect immediately when a subscription targets it exclusively",
            factory.openedSinceReset.any { it.url == deadRelay }
        )
    }

    @Test
    fun `connected non-default extra relay never throttles default DM relays into 15m background backoff`() {
        val manager = newManager()
        val relays = NostrRelayManager.defaultRelays()
        val deadDefaultRelay = relays[0]
        val extraHealthyRelay = "wss://extra-healthy.example"

        manager.connect()
        dispatcher.scheduler.runCurrent()
        manager.connectToRelays(listOf(extraHealthyRelay))
        dispatcher.scheduler.runCurrent()

        // Only the extra (non-default) relay is connected; all default DM relays are disconnected.
        openRelay(extraHealthyRelay)
        failRelayIntoBackgroundThrottle(deadDefaultRelay)

        // Default DM relays must retry on normal backoff instead of 15-minute background throttle.
        factory.reset()
        advance(RelayReconnectPolicy.backoffMs(4) + 1L)
        assertTrue(
            "default DM relay must not be background-throttled when only a non-default relay is connected",
            factory.openedSinceReset.any { it.url == deadDefaultRelay }
        )
    }

    @Test
    fun `background-throttled extra relay wakes immediately when last healthy extra relay is released`() {
        val manager = newManager()
        val deadExtraRelay = "wss://extra-dead.example"
        val healthyExtraRelay = "wss://extra-healthy.example"

        manager.connect()
        dispatcher.scheduler.runCurrent()
        manager.connectToRelays(listOf(deadExtraRelay, healthyExtraRelay))
        dispatcher.scheduler.runCurrent()

        openRelay(healthyExtraRelay)
        failRelayIntoBackgroundThrottle(deadExtraRelay)

        factory.reset()
        advance(RelayReconnectPolicy.backoffMs(4) + 1L)
        assertFalse(factory.openedSinceReset.any { it.url == deadExtraRelay })

        // Releasing the sole connected extra relay must wake throttled relays immediately.
        factory.reset()
        manager.releaseRelays(listOf(healthyExtraRelay))
        dispatcher.scheduler.runCurrent()

        assertTrue(
            "releasing the last healthy alternative must wake throttled relays immediately",
            factory.openedSinceReset.any { it.url == deadExtraRelay }
        )
    }

    @Test
    fun `getRelayStatuses reports live sent and received counters without waiting for reconnect`() {
        val manager = newManager()
        val targetRelay = NostrRelayManager.defaultRelays()[0]
        manager.connect()
        dispatcher.scheduler.runCurrent()

        val (ws, listener) = openRelay(targetRelay)
        val identity = NostrIdentity.fromPrivateKey("33".repeat(32))
        val event = NostrEvent(
            pubkey = identity.publicKeyHex,
            createdAt = 1_700_000_000,
            kind = NostrKind.TEXT_NOTE,
            tags = emptyList(),
            content = "live-counter-check"
        ).sign(identity.privateKeyHex)

        manager.sendEvent(event, relayUrls = listOf(targetRelay))
        dispatcher.scheduler.runCurrent()

        val inboundJson = """["EVENT","sub-1",{"id":"${event.id}","pubkey":"${event.pubkey}","created_at":${event.createdAt},"kind":${event.kind},"tags":[],"content":"live-counter-check","sig":"${event.sig}"}]"""
        listener.onMessage(ws, inboundJson)

        val liveStatus = manager.getRelayStatuses().first { it.url == targetRelay }
        assertEquals(1, liveStatus.messagesSent)
        assertEquals(1, liveStatus.messagesReceived)
    }

    @Test
    fun `revoked deliveryGuard and cancelPendingEvents prevent queued publications from flushing on relay open`() {
        val manager = newManager()
        val targetRelay = NostrRelayManager.defaultRelays()[0]
        val identity = NostrIdentity.fromPrivateKey("44".repeat(32))

        fun signed(content: String): NostrEvent = NostrEvent(
            pubkey = identity.publicKeyHex,
            createdAt = 1_700_000_000,
            kind = NostrKind.EPHEMERAL_EVENT,
            tags = listOf(listOf("r", "u4pruy")),
            content = content
        ).sign(identity.privateKeyHex)

        val cancelledByOwner = signed("cancelled-by-owner")
        val revokedByGuard = signed("revoked-by-guard")
        val keptEvent = signed("kept-event")

        var guardAllowed = true
        assertTrue(
            manager.sendEvent(
                cancelledByOwner,
                relayUrls = listOf(targetRelay),
                owner = "mesh-bridge-outbound",
                deliveryGuard = { true }
            )
        )
        assertTrue(
            manager.sendEvent(
                revokedByGuard,
                relayUrls = listOf(targetRelay),
                owner = "other-owner",
                deliveryGuard = { guardAllowed }
            )
        )
        assertTrue(
            manager.sendEvent(
                keptEvent,
                relayUrls = listOf(targetRelay),
                owner = "keep-owner",
                deliveryGuard = { true }
            )
        )

        // Revoke consent before the target relay WebSocket opens.
        manager.cancelPendingEvents("mesh-bridge-outbound")
        guardAllowed = false

        manager.connect()
        dispatcher.scheduler.runCurrent()
        val (ws, _) = openRelay(targetRelay)
        dispatcher.scheduler.runCurrent()

        assertEquals(1, ws.sentTexts.size)
        assertTrue(ws.sentTexts.single().contains(keptEvent.id))
        assertFalse(ws.sentTexts.any { it.contains(cancelledByOwner.id) })
        assertFalse(ws.sentTexts.any { it.contains(revokedByGuard.id) })

        // Immediate publish on an already-open relay is also rejected when deliveryGuard is false.
        val blockedNow = signed("blocked-while-open")
        assertFalse(
            manager.sendEvent(
                blockedNow,
                relayUrls = listOf(targetRelay),
                owner = "mesh-bridge-outbound",
                deliveryGuard = { false }
            )
        )
        dispatcher.scheduler.runCurrent()
        assertEquals(1, ws.sentTexts.size)
    }

    @Test
    fun `ephemeral peer uplink never promotes live-GPS geo relays into nonLiveRelayUrls`() {
        val liveRelay1 = "wss://geo-live-1.example"
        val liveRelay2 = "wss://geo-live-2.example"
        val remoteRelay = "wss://geo-remote-3.example"
        val directory = mapOf(
            "u4pruy" to listOf(liveRelay1, liveRelay2),
            "u4pruz" to listOf(liveRelay1, remoteRelay)
        )
        val manager = newManager(
            closestRelaysForGeohash = { gh, n -> directory[gh].orEmpty().take(n) },
            ephemeralUplinkIdleTimeoutMs = 10_000L
        )
        manager.connect()
        dispatcher.scheduler.runCurrent()

        // User opens a live-GPS geohash channel.
        LiveLocationPrivacyGate.update(true)
        val liveToken = requireNotNull(LiveLocationPrivacyGate.captureToken())
        manager.ensureGeohashRelaysConnected(
            geohash = "u4pruy",
            nRelays = 5,
            includeDefaults = false,
            liveLocationToken = liveToken
        )
        dispatcher.scheduler.runCurrent()
        val (liveWs1, _) = openRelay(liveRelay1)
        val (liveWs2, _) = openRelay(liveRelay2)

        // Nearby peer deposits a TO_GATEWAY uplink for the same live geohash (and another overlapping it).
        val identity = NostrIdentity.fromPrivateKey("66".repeat(32))
        val peerEventSame = NostrEvent(
            pubkey = identity.publicKeyHex,
            createdAt = 1_700_000_000,
            kind = NostrKind.EPHEMERAL_EVENT,
            tags = listOf(listOf("g", "u4pruy")),
            content = "peer-uplink-same"
        ).sign(identity.privateKeyHex)
        val peerEventOverlap = NostrEvent(
            pubkey = identity.publicKeyHex,
            createdAt = 1_700_000_001,
            kind = NostrKind.EPHEMERAL_EVENT,
            tags = listOf(listOf("g", "u4pruz")),
            content = "peer-uplink-overlap"
        ).sign(identity.privateKeyHex)

        assertTrue(
            manager.sendEventToGeohash(
                event = peerEventSame,
                geohash = "u4pruy",
                includeDefaults = false,
                nRelays = 5,
                liveLocationToken = null,
                fallbackToDefaults = false,
                owner = "mesh-bridge",
                ephemeral = true
            )
        )
        assertTrue(
            manager.sendEventToGeohash(
                event = peerEventOverlap,
                geohash = "u4pruz",
                includeDefaults = false,
                nRelays = 5,
                liveLocationToken = null,
                fallbackToDefaults = false,
                owner = "mesh-bridge",
                ephemeral = true
            )
        )
        dispatcher.scheduler.runCurrent()
        val (remoteWs, _) = openRelay(remoteRelay)
        dispatcher.scheduler.runCurrent()

        assertEquals(2, liveWs1.sentTexts.size)
        assertEquals(1, liveWs2.sentTexts.size)
        assertEquals(1, remoteWs.sentTexts.size)

        // Revoking live location MUST immediately tear down both live-GPS relays and clear the
        // live geohash mapping, proving the peer uplinks did not poison live provenance.
        LiveLocationPrivacyGate.update(false)
        dispatcher.scheduler.runCurrent()

        val trackedUrls = manager.getRelayStatuses().map { it.url }.toSet()
        assertFalse("liveRelay1 must be torn down on live revocation", liveRelay1 in trackedUrls)
        assertFalse("liveRelay2 must be torn down on live revocation", liveRelay2 in trackedUrls)
        assertTrue("liveWs1 must be cancelled on revocation", liveWs1.cancelled)
        assertTrue("liveWs2 must be cancelled on revocation", liveWs2.cancelled)
        assertTrue("live geohash mapping must be cleared", manager.getRelaysForGeohash("u4pruy").isEmpty())
        assertTrue("remote ephemeral relay still tracked until idle/release", remoteRelay in trackedUrls)

        // Advancing past idle timeout releases the remote ephemeral relay too.
        advance(10_001L)
        val afterIdle = manager.getRelayStatuses().map { it.url }.toSet()
        assertFalse("idle ephemeral relay must auto-release", remoteRelay in afterIdle)
        assertTrue("remoteWs must be closed on idle release", remoteWs.closed)
    }

    @Test
    fun `owner relay leases isolate rendezvous relays and release them on cell switch or disable`() {
        val sharedUserRelay = "wss://geo-shared.example"
        val cellARelay = "wss://geo-cell-a.example"
        val cellBRelay = "wss://geo-cell-b.example"
        val directory = mapOf(
            "ezs42e" to listOf(sharedUserRelay),
            "u4pruy" to listOf(sharedUserRelay, cellARelay),
            "u4pruz" to listOf(sharedUserRelay, cellBRelay)
        )
        val manager = newManager(
            closestRelaysForGeohash = { gh, n -> directory[gh].orEmpty().take(n) }
        )
        manager.connect()
        dispatcher.scheduler.runCurrent()

        // User has a persistent manual geohash channel on sharedUserRelay.
        manager.ensureGeohashRelaysConnected("ezs42e", nRelays = 5, includeDefaults = false, liveLocationToken = null)
        dispatcher.scheduler.runCurrent()
        val (sharedWs, _) = openRelay(sharedUserRelay)

        // Mesh Bridge acquires a rendezvous lease for cell A (non-live peer-advertised cell).
        val leasedA = manager.acquireGeohashRelayLease(
            leaseKey = "mesh-bridge-rendezvous",
            geohashes = listOf("u4pruy"),
            nRelays = 5,
            includeDefaults = false,
            liveLocationToken = null
        )
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(sharedUserRelay, cellARelay), leasedA)
        val (cellAWs, _) = openRelay(cellARelay)
        assertTrue(cellARelay in manager.getRelayStatuses().map { it.url })

        // Switching the rendezvous lease to cell B must immediately close cellARelay.
        val leasedB = manager.acquireGeohashRelayLease(
            leaseKey = "mesh-bridge-rendezvous",
            geohashes = listOf("u4pruz"),
            nRelays = 5,
            includeDefaults = false,
            liveLocationToken = null
        )
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(sharedUserRelay, cellBRelay), leasedB)
        assertTrue("cellARelay must close when dropped from lease", cellAWs.closed)
        assertFalse(cellARelay in manager.getRelayStatuses().map { it.url })
        val (cellBWs, _) = openRelay(cellBRelay)

        // Releasing the rendezvous lease (bridge disabled) closes cellBRelay while preserving
        // sharedUserRelay and default relays.
        manager.releaseRelayLease("mesh-bridge-rendezvous")
        dispatcher.scheduler.runCurrent()
        val remaining = manager.getRelayStatuses().map { it.url }.toSet()
        assertTrue("cellBRelay must close when lease is released", cellBWs.closed)
        assertFalse(cellBRelay in remaining)
        assertFalse("sharedUserRelay must stay open for user geohash", sharedWs.closed)
        assertTrue(sharedUserRelay in remaining)
        assertTrue(NostrRelayManager.defaultRelays().all { it in remaining })
    }

    @Test
    fun `ephemeral uplink relays enforce bounded LRU cap and immediate owner release`() {
        val manager = newManager(
            closestRelaysForGeohash = { gh, _ -> listOf("wss://ephemeral-$gh.example") },
            ephemeralUplinkIdleTimeoutMs = 60_000L
        )
        manager.connect()
        dispatcher.scheduler.runCurrent()

        val identity = NostrIdentity.fromPrivateKey("77".repeat(32))
        val geohashes = (0 until 24).map { idx ->
            val a = "0123456789bcdefghjkmnpqrstuvwxyz"[idx % 32]
            "u4pru$a"
        }

        // Send and deliver uplinks across 24 distinct geohashes (> MAX_EPHEMERAL_UPLINK_RELAYS = 16).
        geohashes.forEachIndexed { idx, gh ->
            val event = NostrEvent(
                pubkey = identity.publicKeyHex,
                createdAt = 1_700_000_000 + idx,
                kind = NostrKind.EPHEMERAL_EVENT,
                tags = listOf(listOf("g", gh)),
                content = "uplink-$idx"
            ).sign(identity.privateKeyHex)
            assertTrue(
                manager.sendEventToGeohash(
                    event = event,
                    geohash = gh,
                    includeDefaults = false,
                    nRelays = 1,
                    liveLocationToken = null,
                    fallbackToDefaults = false,
                    owner = "mesh-bridge",
                    ephemeral = true
                )
            )
            dispatcher.scheduler.runCurrent()
            openRelay("wss://ephemeral-$gh.example")
            dispatcher.scheduler.runCurrent()
        }

        val defaultCount = NostrRelayManager.defaultRelays().size
        val extraRelays = manager.getRelayStatuses()
            .map { it.url }
            .filterNot { it in NostrRelayManager.defaultRelays() }
        assertTrue(
            "Ephemeral relays must be capped at ${NostrRelayManager.MAX_EPHEMERAL_UPLINK_RELAYS}, got ${extraRelays.size}",
            extraRelays.size <= NostrRelayManager.MAX_EPHEMERAL_UPLINK_RELAYS
        )
        assertFalse(
            "Oldest LRU ephemeral relay must have been evicted",
            "wss://ephemeral-${geohashes.first()}.example" in extraRelays
        )

        // Disabling Mesh Bridge calls cancelPendingEvents + releaseEphemeralRelays -> zero leaks.
        manager.cancelPendingEvents("mesh-bridge")
        manager.releaseEphemeralRelays("mesh-bridge")
        dispatcher.scheduler.runCurrent()
        assertEquals(defaultCount, manager.getRelayStatuses().size)
    }

    @Test
    fun `live rendezvous lease is torn down on live-location revocation and unreachable ephemeral relays expire`() {
        val liveRendezvousRelay = "wss://geo-live-rendezvous.example"
        val deadEphemeralRelay = "wss://ephemeral-dead.example"
        val directory = mapOf(
            "u4pruy" to listOf(liveRendezvousRelay),
            "ezs42e" to listOf(deadEphemeralRelay)
        )
        val manager = newManager(
            closestRelaysForGeohash = { gh, n -> directory[gh].orEmpty().take(n) },
            ephemeralUplinkIdleTimeoutMs = 5_000L
        )
        manager.connect()
        dispatcher.scheduler.runCurrent()

        LiveLocationPrivacyGate.update(true)
        val token = requireNotNull(LiveLocationPrivacyGate.captureToken())
        val leased = manager.acquireGeohashRelayLease(
            leaseKey = "mesh-bridge-rendezvous",
            geohashes = listOf("u4pruy"),
            nRelays = 5,
            includeDefaults = false,
            liveLocationToken = token
        )
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(liveRendezvousRelay), leased)
        val (liveWs, _) = openRelay(liveRendezvousRelay)

        // Revoking live location immediately tears down the live rendezvous relay.
        LiveLocationPrivacyGate.update(false)
        dispatcher.scheduler.runCurrent()
        assertTrue(liveWs.cancelled)
        assertFalse(liveRendezvousRelay in manager.getRelayStatuses().map { it.url })

        // An ephemeral uplink to a dead/unreachable relay (never calls onOpen) expires after idle timeout.
        val identity = NostrIdentity.fromPrivateKey("88".repeat(32))
        val event = NostrEvent(
            pubkey = identity.publicKeyHex,
            createdAt = 1_700_000_000,
            kind = NostrKind.EPHEMERAL_EVENT,
            tags = listOf(listOf("g", "ezs42e")),
            content = "unreachable-uplink"
        ).sign(identity.privateKeyHex)
        assertTrue(
            manager.sendEventToGeohash(
                event = event,
                geohash = "ezs42e",
                includeDefaults = false,
                nRelays = 1,
                liveLocationToken = null,
                fallbackToDefaults = false,
                owner = "mesh-bridge",
                ephemeral = true
            )
        )
        dispatcher.scheduler.runCurrent()
        assertTrue(deadEphemeralRelay in manager.getRelayStatuses().map { it.url })

        advance(5_001L)
        assertFalse(
            "unreachable ephemeral relay must be released after idle window",
            deadEphemeralRelay in manager.getRelayStatuses().map { it.url }
        )
    }

    @Test
    fun `closing rendezvous subscription before lease replacement releases dropped relay and observeOnly avoids dedup poisoning`() {
        val sharedRelay = "wss://geo-rv-shared.example"
        val droppedRelay = "wss://geo-rv-dropped.example"
        val replacementRelay = "wss://geo-rv-new.example"
        var activeCellRelays = listOf(sharedRelay, droppedRelay)
        val manager = newManager(
            closestRelaysForGeohash = { _, n -> activeCellRelays.take(n) }
        )
        manager.connect()
        dispatcher.scheduler.runCurrent()

        LiveLocationPrivacyGate.update(true)
        val token = requireNotNull(LiveLocationPrivacyGate.captureToken())

        // 1. Acquire live rendezvous lease and open an observeOnly subscription targeting both relays.
        val firstLease = manager.acquireGeohashRelayLease(
            leaseKey = "mesh-bridge-rendezvous",
            geohashes = listOf("u4pruy"),
            nRelays = 5,
            includeDefaults = false,
            liveLocationToken = token
        )
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(sharedRelay, droppedRelay), firstLease)
        val (sharedWs, sharedListener) = openRelay(sharedRelay)
        val (droppedWs, _) = openRelay(droppedRelay)

        val receivedEvents = mutableListOf<NostrEvent>()
        val firstSubId = "mesh-bridge-rendezvous-1"
        manager.subscribe(
            filter = NostrFilter.bridgeRendezvous(cells = setOf("u4pruy")),
            id = firstSubId,
            handler = { receivedEvents += it },
            targetRelayUrls = firstLease,
            owner = "mesh-bridge",
            liveLocationToken = token,
            observeOnly = true
        )
        dispatcher.scheduler.runCurrent()

        // 2. Verify observeOnly = true prevents a malicious relay from poisoning NostrEventDeduplicator
        //    with a forged event reusing a genuine event's ID.
        val forgedFrame =
            """["EVENT","$firstSubId",{"id":"dup-id-1","pubkey":"${"aa".repeat(32)}","created_at":1700000000,"kind":20000,"tags":[["r","u4pruy"]],"content":"forged","sig":"${"00".repeat(64)}"}]"""
        val genuineFrame =
            """["EVENT","$firstSubId",{"id":"dup-id-1","pubkey":"${"bb".repeat(32)}","created_at":1700000000,"kind":20000,"tags":[["r","u4pruy"]],"content":"genuine","sig":"${"11".repeat(64)}"}]"""
        sharedListener.onMessage(sharedWs, forgedFrame)
        sharedListener.onMessage(sharedWs, genuineFrame)
        assertEquals(listOf("forged", "genuine"), receivedEvents.map { it.content })

        // 3. Directory refresh drops droppedRelay and introduces replacementRelay.
        //    Closing the previous rendezvous subscription BEFORE replacing the lease ensures
        //    droppedRelay is not pinned by activeSubscriptions and is immediately closed + removed
        //    from relaysList and liveLocationRelayTokens.
        activeCellRelays = listOf(sharedRelay, replacementRelay)
        manager.unsubscribe(firstSubId)
        val secondLease = manager.acquireGeohashRelayLease(
            leaseKey = "mesh-bridge-rendezvous",
            geohashes = listOf("u4pruy"),
            nRelays = 5,
            includeDefaults = false,
            liveLocationToken = token
        )
        dispatcher.scheduler.runCurrent()

        assertEquals(listOf(sharedRelay, replacementRelay), secondLease)
        assertTrue("droppedRelay WebSocket must be closed on lease replacement", droppedWs.closed)
        assertFalse(
            "droppedRelay must be removed from relaysList",
            droppedRelay in manager.getRelayStatuses().map { it.url }
        )
        assertFalse("sharedRelay must stay open", sharedWs.closed)

        val liveTokensField = NostrRelayManager::class.java.getDeclaredField("liveLocationRelayTokens")
        liveTokensField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val liveTokens = liveTokensField.get(manager) as Map<String, Long>
        assertFalse("droppedRelay must be removed from liveLocationRelayTokens", droppedRelay in liveTokens)
        assertEquals(token, liveTokens[sharedRelay])
        assertEquals(token, liveTokens[replacementRelay])
    }

    @Test
    fun `rapid subscribe then unsubscribe does not send orphaned REQ or drop sibling subscriptions`() {
        val manager = newManager()
        val targetRelay = NostrRelayManager.defaultRelays()[0]
        manager.connect()
        dispatcher.scheduler.runCurrent()
        val (ws, _) = openRelay(targetRelay)

        // Rapidly subscribe two subscriptions and immediately unsubscribe one before the IO
        // coroutines execute on the scheduler.
        manager.subscribe(
            filter = NostrFilter(kinds = listOf(NostrKind.EPHEMERAL_EVENT)),
            id = "sub-keep",
            handler = {},
            targetRelayUrls = listOf(targetRelay)
        )
        manager.subscribe(
            filter = NostrFilter(kinds = listOf(NostrKind.EPHEMERAL_EVENT)),
            id = "sub-churn",
            handler = {},
            targetRelayUrls = listOf(targetRelay)
        )
        manager.unsubscribe("sub-churn")
        dispatcher.scheduler.runCurrent()

        assertTrue(
            "sub-keep REQ must be sent",
            ws.sentTexts.any { it.contains(""""REQ","sub-keep"""") }
        )
        assertFalse(
            "rapidly unsubscribed sub-churn must NOT send an orphaned REQ",
            ws.sentTexts.any { it.contains(""""REQ","sub-churn"""") }
        )
        val report = manager.validateSubscriptionConsistency()
        assertTrue(
            "Subscription map must remain consistent: ${report.inconsistencies}",
            report.isConsistent
        )
    }

    @Test
    fun `concurrent unsubscribe during REQ send closes orphaned subscription without clobbering sibling`() {
        val manager = newManager()
        val targetRelay = NostrRelayManager.defaultRelays()[0]
        manager.connect()
        dispatcher.scheduler.runCurrent()
        val (ws, _) = openRelay(targetRelay)

        // Establish a sibling subscription first.
        manager.subscribe(
            filter = NostrFilter(kinds = listOf(NostrKind.EPHEMERAL_EVENT)),
            id = "sub-sibling",
            handler = {},
            targetRelayUrls = listOf(targetRelay)
        )
        dispatcher.scheduler.runCurrent()

        // Hook FakeWebSocket.send so that right as REQ for "sub-race" is transmitted (before
        // subscriptions.compute runs), unsubscribe("sub-race") executes concurrently.
        var triggeredRace = false
        ws.onSend = { text ->
            if (!triggeredRace && text.contains(""""REQ","sub-race"""")) {
                triggeredRace = true
                manager.unsubscribe("sub-race")
            }
        }

        manager.subscribe(
            filter = NostrFilter(kinds = listOf(NostrKind.EPHEMERAL_EVENT)),
            id = "sub-race",
            handler = {},
            targetRelayUrls = listOf(targetRelay)
        )
        dispatcher.scheduler.runCurrent()

        assertTrue("Race hook must have triggered", triggeredRace)
        assertEquals(
            "Orphaned sub-race REQ must be paired with exactly one CLOSE",
            1,
            ws.sentTexts.count { it.contains(""""CLOSE","sub-race"""") }
        )
        val report = manager.validateSubscriptionConsistency()
        assertTrue(
            "Sibling subscription must be preserved and sub-race removed: ${report.inconsistencies}",
            report.isConsistent
        )
        assertEquals(1, manager.getActiveSubscriptionCount())
    }

    @Test
    fun `ephemeral sendEventConfirmed never queues stale pins for connecting inbox relays and honors deliveryGuard`() {
        val manager = newManager()
        val defaultRelay = NostrRelayManager.defaultRelays()[0]
        val slowInboxRelay = "wss://slow-inbox.example"
        val identity = NostrIdentity.fromPrivateKey("99".repeat(32))

        fun signed(content: String): NostrEvent = NostrEvent(
            pubkey = identity.publicKeyHex,
            createdAt = 1_700_000_000,
            kind = NostrKind.GIFT_WRAP,
            tags = listOf(listOf("p", identity.publicKeyHex)),
            content = content
        ).sign(identity.privateKeyHex)

        manager.connect()
        dispatcher.scheduler.runCurrent()
        val (defaultWs, _) = openRelay(defaultRelay)

        val crewPin = signed("crew-live-pin")
        var confirmedResult: Boolean? = null
        manager.sendEventConfirmed(
            event = crewPin,
            extraRelayUrls = listOf(slowInboxRelay),
            queueConnectingInboxes = false,
            deliveryGuard = { true }
        ) { accepted -> confirmedResult = accepted }
        dispatcher.scheduler.runCurrent()

        assertTrue("Connected default relay should receive the pin immediately", defaultWs.sentTexts.any { it.contains(crewPin.id) })

        // When slowInboxRelay connects later (e.g., hours after sharing stopped), the ephemeral
        // pin must NOT be flushed to it.
        val (slowWs, _) = openRelay(slowInboxRelay)
        dispatcher.scheduler.runCurrent()
        assertFalse(
            "Ephemeral sendEventConfirmed must not queue pins for connecting inbox relays",
            slowWs.sentTexts.any { it.contains(crewPin.id) }
        )

        // Revoked deliveryGuard rejects immediately without touching sockets.
        val blockedPin = signed("crew-pin-after-stop")
        var blockedResult: Boolean? = null
        manager.sendEventConfirmed(
            event = blockedPin,
            extraRelayUrls = listOf(slowInboxRelay),
            queueConnectingInboxes = false,
            deliveryGuard = { false }
        ) { accepted -> blockedResult = accepted }
        dispatcher.scheduler.runCurrent()
        assertEquals(false, blockedResult)
        assertFalse(defaultWs.sentTexts.any { it.contains(blockedPin.id) })
        assertFalse(slowWs.sentTexts.any { it.contains(blockedPin.id) })
        assertEquals(null, confirmedResult) // still awaiting OK or timeout
    }

    @Test
    fun `sendEvent respects queueWhenOffline false and ttlMs expiration`() {
        val manager = newManager()
        val targetRelay = NostrRelayManager.defaultRelays()[0]
        val identity = NostrIdentity.fromPrivateKey("aa".repeat(32))

        fun signed(content: String): NostrEvent = NostrEvent(
            pubkey = identity.publicKeyHex,
            createdAt = 1_700_000_000,
            kind = NostrKind.EPHEMERAL_EVENT,
            tags = emptyList(),
            content = content
        ).sign(identity.privateKeyHex)

        val noQueueEvent = signed("presence-offline")
        val shortTtlEvent = signed("short-ttl")
        val longTtlEvent = signed("long-ttl")

        assertFalse(
            "queueWhenOffline=false must return false when no target relay is connected",
            manager.sendEvent(noQueueEvent, relayUrls = listOf(targetRelay), queueWhenOffline = false)
        )
        assertTrue(
            manager.sendEvent(shortTtlEvent, relayUrls = listOf(targetRelay), ttlMs = 5_000L)
        )
        assertTrue(
            manager.sendEvent(longTtlEvent, relayUrls = listOf(targetRelay), ttlMs = 60_000L)
        )

        // Advance past shortTtlEvent expiry before connecting.
        advance(10_000L)
        manager.connect()
        dispatcher.scheduler.runCurrent()
        val (ws, _) = openRelay(targetRelay)
        dispatcher.scheduler.runCurrent()

        assertEquals(1, ws.sentTexts.size)
        assertTrue(ws.sentTexts.single().contains(longTtlEvent.id))
        assertFalse(ws.sentTexts.any { it.contains(shortTtlEvent.id) })
        assertFalse(ws.sentTexts.any { it.contains(noQueueEvent.id) })
    }

    @Test
    fun `pendingGiftWrapIDs stays bounded and is cleared on panic`() {
        val manager = newManager()
        NostrRelayManager.clearPendingGiftWraps()

        repeat(NostrRelayManager.MAX_PENDING_GIFT_WRAP_IDS + 50) { index ->
            NostrRelayManager.registerPendingGiftWrap("gw-$index")
        }
        assertEquals(NostrRelayManager.MAX_PENDING_GIFT_WRAP_IDS, NostrRelayManager.pendingGiftWrapCount())

        manager.clearAllOnPanic(reconnect = false)
        assertEquals(0, NostrRelayManager.pendingGiftWrapCount())
    }

    @Test
    fun `forged event from malicious relay does not poison non-observeOnly deduplication for honest relay`() {
        val manager = newManager()
        val relays = NostrRelayManager.defaultRelays()
        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        val genuine = NostrEvent(
            pubkey = sender.publicKeyHex,
            createdAt = 1_700_000_000,
            kind = NostrKind.GIFT_WRAP,
            tags = listOf(listOf("p", recipient.publicKeyHex)),
            content = "ciphertext-payload"
        ).sign(sender.privateKeyHex)

        assertForgedDoesNotPoisonHonestDelivery(manager, relays[0], relays[1], genuine) { onEvent ->
            manager.subscribe(
                filter = NostrFilter.giftWrapsFor(recipient.publicKeyHex),
                id = "dm-sub-auth",
                handler = onEvent,
                targetRelayUrls = relays.take(2)
            )
        }
    }

    @Test
    fun `subscribeForGeohash rejects forged event without poisoning genuine event and delivers via intact subscription`() {
        val maliciousGeoRelay = "wss://geo-malicious.example"
        val honestGeoRelay = "wss://geo-honest.example"
        val manager = newManager(
            closestRelaysForGeohash = { _, n -> listOf(maliciousGeoRelay, honestGeoRelay).take(n) }
        )
        val geohash = "u4pruy"
        val author = NostrIdentity.generate()
        val genuine = NostrEvent(
            pubkey = author.publicKeyHex,
            createdAt = 1_700_000_000,
            kind = NostrKind.EPHEMERAL_EVENT,
            tags = listOf(listOf("g", geohash)),
            content = "hello geohash"
        ).sign(author.privateKeyHex)

        val subId = assertForgedDoesNotPoisonHonestDelivery(manager, maliciousGeoRelay, honestGeoRelay, genuine) { onEvent ->
            manager.subscribeForGeohash(
                geohash = geohash,
                filter = NostrFilter.geohashMessages(geohash),
                id = "geo-sub-auth",
                handler = onEvent,
                includeDefaults = false,
                nRelays = 2
            )
        }
        assertEquals(geohash, manager.getActiveSubscriptions()[subId]?.originGeohash)
    }

    private fun assertForgedDoesNotPoisonHonestDelivery(
        manager: NostrRelayManager,
        maliciousUrl: String,
        honestUrl: String,
        genuine: NostrEvent,
        subscribe: ((NostrEvent) -> Unit) -> String
    ): String {
        Dispatchers.setMain(dispatcher)
        try {
            manager.connect()
            dispatcher.scheduler.runCurrent()
            val received = mutableListOf<NostrEvent>()
            val subId = subscribe { received += it }
            dispatcher.scheduler.runCurrent()
            val (maliciousWs, maliciousListener) = openRelay(maliciousUrl)
            val (honestWs, honestListener) = openRelay(honestUrl)

            val forged = genuine.copy(sig = "00".repeat(64))
            repeat(3) {
                maliciousListener.onMessage(maliciousWs, """["EVENT","$subId",${forged.toJsonString()}]""")
            }
            dispatcher.scheduler.runCurrent()
            assertTrue("Forged event must not reach subscriber", received.isEmpty())
            assertFalse(NostrEventDeduplicator.getInstance().contains(genuine.id))

            honestListener.onMessage(honestWs, """["EVENT","$subId",${genuine.toJsonString()}]""")
            dispatcher.scheduler.runCurrent()
            assertEquals(listOf(genuine), received)

            maliciousListener.onMessage(maliciousWs, """["EVENT","$subId",${genuine.toJsonString()}]""")
            dispatcher.scheduler.runCurrent()
            assertEquals(1, received.size)
            return subId
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `admitted event still delivers across normal unsubscribe handoff while panic clear suppresses queued dispatch`() {
        Dispatchers.setMain(dispatcher)
        try {
            val manager = newManager()
            val relayUrl = NostrRelayManager.defaultRelays()[0]
            manager.connect()
            dispatcher.scheduler.runCurrent()
            val (ws, listener) = openRelay(relayUrl)

            val sender = NostrIdentity.generate()
            val recipient = NostrIdentity.generate()
            fun signedGiftWrap(content: String) = NostrEvent(
                pubkey = sender.publicKeyHex,
                createdAt = 1_700_000_000,
                kind = NostrKind.GIFT_WRAP,
                tags = listOf(listOf("p", recipient.publicKeyHex)),
                content = content
            ).sign(sender.privateKeyHex)

            val handoffReceived = mutableListOf<NostrEvent>()
            val handoffSubId = "geo-dm-handoff"
            manager.subscribe(
                filter = NostrFilter.giftWrapsFor(recipient.publicKeyHex),
                id = handoffSubId,
                handler = { handoffReceived += it },
                targetRelayUrls = listOf(relayUrl)
            )
            dispatcher.scheduler.runCurrent()

            val handoffEvent = signedGiftWrap("handoff-payload")
            listener.onMessage(ws, """["EVENT","$handoffSubId",${handoffEvent.toJsonString()}]""")
            manager.unsubscribe(handoffSubId)
            dispatcher.scheduler.runCurrent()
            assertEquals(listOf(handoffEvent), handoffReceived)

            val panicReceived = mutableListOf<NostrEvent>()
            val panicSubId = "chat-messages-panic"
            manager.subscribe(
                filter = NostrFilter.giftWrapsFor(recipient.publicKeyHex),
                id = panicSubId,
                handler = { panicReceived += it },
                targetRelayUrls = listOf(relayUrl)
            )
            dispatcher.scheduler.runCurrent()

            val panicEvent = signedGiftWrap("pre-panic-payload")
            listener.onMessage(ws, """["EVENT","$panicSubId",${panicEvent.toJsonString()}]""")
            manager.clearAllOnPanic(reconnect = false)
            dispatcher.scheduler.runCurrent()
            assertTrue("Panic clear must suppress queued pre-panic dispatch", panicReceived.isEmpty())
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `live-location revocation after admission evicts event id so non-live replay delivers`() {
        Dispatchers.setMain(dispatcher)
        try {
            val manager = newManager()
            val relayUrl = NostrRelayManager.defaultRelays()[0]
            manager.connect()
            dispatcher.scheduler.runCurrent()
            val (ws, listener) = openRelay(relayUrl)

            LiveLocationPrivacyGate.update(true)
            val liveToken = requireNotNull(LiveLocationPrivacyGate.captureToken())
            val sender = NostrIdentity.generate()
            val recipient = NostrIdentity.generate()
            val genuine = NostrEvent(
                pubkey = sender.publicKeyHex,
                createdAt = 1_700_000_000,
                kind = NostrKind.GIFT_WRAP,
                tags = listOf(listOf("p", recipient.publicKeyHex)),
                content = "geo-dm-payload"
            ).sign(sender.privateKeyHex)

            val liveReceived = mutableListOf<NostrEvent>()
            val liveSubId = "geo-dm-live"
            manager.subscribe(
                filter = NostrFilter.giftWrapsFor(recipient.publicKeyHex),
                id = liveSubId,
                handler = { liveReceived += it },
                targetRelayUrls = listOf(relayUrl),
                liveLocationToken = liveToken
            )
            dispatcher.scheduler.runCurrent()

            // Admitted on the socket thread, then live-location consent is revoked before Main runs.
            listener.onMessage(ws, """["EVENT","$liveSubId",${genuine.toJsonString()}]""")
            assertTrue(NostrEventDeduplicator.getInstance().contains(genuine.id))
            LiveLocationPrivacyGate.update(false)
            dispatcher.scheduler.runCurrent()

            assertTrue("Revoked live subscription must not deliver event", liveReceived.isEmpty())
            assertFalse(
                "Dropped revoked event must be evicted from deduplicator for replay",
                NostrEventDeduplicator.getInstance().contains(genuine.id)
            )

            // Reopening the conversation without live-location gating delivers the replayed DM.
            val conversationReceived = mutableListOf<NostrEvent>()
            val conversationSubId = "geo-dm-conversation"
            manager.subscribe(
                filter = NostrFilter.giftWrapsFor(recipient.publicKeyHex),
                id = conversationSubId,
                handler = { conversationReceived += it },
                targetRelayUrls = listOf(relayUrl),
                liveLocationToken = null
            )
            dispatcher.scheduler.runCurrent()

            listener.onMessage(ws, """["EVENT","$conversationSubId",${genuine.toJsonString()}]""")
            dispatcher.scheduler.runCurrent()
            assertEquals(listOf(genuine), conversationReceived)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun newManager(
        closestRelaysForGeohash: (String, Int) -> List<String> = RelayDirectory::closestRelaysForGeohash,
        ephemeralUplinkIdleTimeoutMs: Long = NostrRelayManager.EPHEMERAL_UPLINK_IDLE_RELEASE_MS
    ) = NostrRelayManager(
        webSocketFactory = { factory },
        scope = scope,
        monotonicClockMs = { fakeMonoMs.get() },
        awaitTorRoute = { true },
        backgroundStateFlow = isBackground,
        closestRelaysForGeohash = closestRelaysForGeohash,
        ephemeralUplinkIdleTimeoutMs = ephemeralUplinkIdleTimeoutMs
    )

    private fun openRelay(url: String): Pair<FakeWebSocket, WebSocketListener> {
        val openResponse = Response.Builder()
            .request(Request.Builder().url("https://relay.example").build())
            .protocol(Protocol.HTTP_1_1)
            .code(101)
            .message("Switching Protocols")
            .build()
        return factory.openedWithListeners.last { it.first.url == url }.also { (ws, listener) ->
            listener.onOpen(ws, openResponse)
        }
    }

    private fun failRelayIntoBackgroundThrottle(relayUrl: String) {
        repeat(4) { attempt ->
            val (ws, listener) = factory.openedWithListeners.last { it.first.url == relayUrl }
            listener.onFailure(ws, IOException("scripted connect failure"), null)
            if (attempt < 3) {
                advance(RelayReconnectPolicy.backoffMs(attempt + 1) + 1L)
            }
        }
    }

    private fun advance(ms: Long) {
        dispatcher.scheduler.advanceTimeBy(ms)
        fakeMonoMs.addAndGet(ms)
        dispatcher.scheduler.runCurrent()
    }

    private class FakeWebSocketFactory : WebSocket.Factory {
        val openedSinceReset = mutableListOf<FakeWebSocket>()
        val openedWithListeners = mutableListOf<Pair<FakeWebSocket, WebSocketListener>>()

        fun reset() {
            openedSinceReset.clear()
            openedWithListeners.clear()
        }

        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket =
            FakeWebSocket(request).also { ws ->
                openedSinceReset.add(ws)
                openedWithListeners.add(ws to listener)
            }
    }

    private class FakeWebSocket(
        private val originalRequest: Request
    ) : WebSocket {
        val url: String = RELAY_URL_PATTERN.replace(originalRequest.url.toString(), "wss://").trimEnd('/')
        val sentTexts = mutableListOf<String>()
        var onSend: ((String) -> Unit)? = null
        var closed: Boolean = false
        var cancelled: Boolean = false

        override fun request(): Request = originalRequest
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean {
            sentTexts += text
            onSend?.invoke(text)
            return true
        }
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean {
            closed = true
            return true
        }
        override fun cancel() {
            cancelled = true
        }
    }

    private companion object {
        val RELAY_URL_PATTERN = Regex("^https://")
    }
}
