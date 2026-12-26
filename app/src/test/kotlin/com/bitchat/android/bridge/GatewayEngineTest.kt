package com.bitchat.android.bridge

import com.bitchat.android.model.NostrCarrierPacket
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayEngineTest {

    private class Harness(
        var nowMs: Long = 1_700_000_000_000L,
        var relaysConnected: Boolean = true,
        var currentGeohash: String? = "u4pruy",
        var activePlaceFeedGeohashes: Set<String> = emptySet(),
        var gatewayPeers: List<String> = listOf("aabbccdd11223344"),
        var signatureValid: (NostrEvent) -> Boolean = { true },
        var publishSucceeds: Boolean = true,
        var activeLiveLocationTokens: MutableSet<Long> = mutableSetOf(42L),
        var revokeTokenAtTransmissionBoundary: Boolean = false
    ) {
        val published = mutableListOf<Pair<NostrEvent, String>>()
        val broadcasts = mutableListOf<ByteArray>()
        val directedSends = mutableListOf<Pair<String, ByteArray>>()
        val injected = mutableListOf<Pair<NostrEvent, String>>()
        val injectedPlaceFeed = mutableListOf<Pair<NostrEvent, String>>()
        val scheduledTimers = mutableListOf<Pair<Long, () -> Unit>>()

        val engine = GatewayEngine(
            deps = object : GatewayEngine.Dependencies {
                override fun publishToGeohashRelays(event: NostrEvent, geohash: String): Boolean {
                    if (!publishSucceeds) return false
                    published += event to geohash
                    return true
                }
                override fun broadcastCarrierToMesh(payload: ByteArray) {
                    broadcasts += payload
                }
                override fun sendCarrierToPeer(payload: ByteArray, peerId: String): Boolean {
                    directedSends += peerId to payload
                    return true
                }
                override fun availableGatewayPeers(): List<String> = gatewayPeers
                override fun isRelaysConnected(): Boolean = relaysConnected
                override fun currentGeohash(): String? = currentGeohash
                override fun injectInboundGeohashEvent(event: NostrEvent, geohash: String) {
                    injected += event to geohash
                }
                override fun activePlaceFeedGeohashes(): Set<String> = activePlaceFeedGeohashes
                override fun injectInboundPlaceFeedEvent(event: NostrEvent, geohash: String) {
                    injectedPlaceFeed += event to geohash
                }
                override fun acceptsLiveLocationToken(token: Long): Boolean =
                    token in activeLiveLocationTokens
                override fun runWithLiveLocationConsent(
                    liveLocationToken: Long?,
                    action: () -> Boolean
                ): Boolean {
                    if (liveLocationToken != null && revokeTokenAtTransmissionBoundary) {
                        activeLiveLocationTokens.remove(liveLocationToken)
                    }
                    if (liveLocationToken != null && liveLocationToken !in activeLiveLocationTokens) {
                        return false
                    }
                    return action()
                }
            },
            nowMs = { nowMs },
            verifySignature = { signatureValid(it) },
            scheduleTimer = { delayMs, action -> scheduledTimers += delayMs to action }
        )

        fun makeEvent(
            id: String,
            geohash: String = "u4pruy",
            kind: Int = NostrKind.EPHEMERAL_EVENT,
            createdAtSec: Int = (nowMs / 1000L).toInt(),
            content: String = "hello synthetic",
            extraTags: List<List<String>> = emptyList()
        ): NostrEvent = NostrEvent(
            id = id,
            pubkey = "11".repeat(32),
            createdAt = createdAtSec,
            kind = kind,
            tags = listOf(listOf("g", geohash)) + extraTags,
            content = content,
            sig = "22".repeat(64)
        )

        fun fireTimers() {
            val pending = scheduledTimers.toList()
            scheduledTimers.clear()
            pending.forEach { it.second() }
        }
    }

    @Test
    fun offlineMeshPeerUplinksToGatewayEvenWhenOwnToggleIsOff() {
        val h = Harness(relaysConnected = false)
        assertFalse(h.engine.isEnabled)

        val event = h.makeEvent("evt-uplink-1")
        assertTrue(h.engine.uplinkViaMesh(event, "u4pruy"))
        assertEquals(1, h.directedSends.size)
        assertEquals("aabbccdd11223344", h.directedSends.first().first)
        val decoded = requireNotNull(NostrCarrierPacket.decode(h.directedSends.first().second))
        assertEquals(NostrCarrierPacket.Direction.TO_GATEWAY, decoded.direction)
        assertEquals("u4pruy", decoded.geohash)
        assertEquals("evt-uplink-1", decoded.toNostrEvent()?.id)
    }

    @Test
    fun uplinkSkippedWhenRelaysAreAlreadyConnected() {
        val h = Harness(relaysConnected = true)
        assertFalse(h.engine.uplinkViaMesh(h.makeEvent("evt-online"), "u4pruy"))
        assertTrue(h.directedSends.isEmpty())
    }

    @Test
    fun gatewayPublishesDepositAndAvoidsSelfEchoDownlink() {
        val h = Harness(relaysConnected = true, currentGeohash = "u4pruy")
        h.engine.setEnabled(true)

        val event = h.makeEvent("evt-deposit-1")
        val carrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", event)
        )
        assertTrue(h.engine.handleMeshCarrier(carrier, "peer-a", directedToUs = true))
        assertEquals(1, h.published.size)
        assertEquals(1, h.injected.size)
        // Accepted deposit broadcasts once as FROM_GATEWAY so other offline peers in the same
        // geohash channel receive it.
        assertEquals(1, h.broadcasts.size)
        val decodedDownlink = requireNotNull(NostrCarrierPacket.decode(h.broadcasts.single()))
        assertEquals(NostrCarrierPacket.Direction.FROM_GATEWAY, decodedDownlink.direction)
        assertEquals("evt-deposit-1", decodedDownlink.toNostrEvent()?.id)

        // Relay echoes our own uplink back: loop suppression must NOT broadcast a second time.
        h.engine.rebroadcastRelayEvent(event, "u4pruy")
        assertEquals(1, h.broadcasts.size)
    }

    @Test
    fun acceptedDepositQueuedUnderDownlinkBudgetDrainsOnceWithoutDroppingOnPublishedId() {
        val h = Harness(relaysConnected = true, currentGeohash = "u4pruy")
        h.engine.setEnabled(true)

        // Saturate the 30/min downlink budget with relay events.
        repeat(30) { i ->
            h.engine.rebroadcastRelayEvent(h.makeEvent("evt-budget-$i"), "u4pruy")
        }
        assertEquals(30, h.broadcasts.size)
        assertEquals(0, h.engine.pendingDownlinkCount)

        // Offline peer A deposits a TO_GATEWAY event while the downlink window is full.
        val deposit = h.makeEvent("evt-deposit-queued")
        val carrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", deposit)
        )
        assertTrue(h.engine.handleMeshCarrier(carrier, "peer-a", directedToUs = true))
        assertEquals(1, h.published.size)
        assertEquals(30, h.broadcasts.size)
        assertEquals(1, h.engine.pendingDownlinkCount)

        // Relay echo arrives while deposit is still queued: must not enqueue a duplicate.
        h.engine.rebroadcastRelayEvent(deposit, "u4pruy")
        assertEquals(1, h.engine.pendingDownlinkCount)
        assertEquals(30, h.broadcasts.size)

        // Advance past the 60-second window and fire the drain timer: queued deposit drains once.
        h.nowMs += 61_000L
        h.fireTimers()
        assertEquals(31, h.broadcasts.size)
        assertEquals(0, h.engine.pendingDownlinkCount)
        val drained = requireNotNull(NostrCarrierPacket.decode(h.broadcasts.last()))
        assertEquals(NostrCarrierPacket.Direction.FROM_GATEWAY, drained.direction)
        assertEquals("evt-deposit-queued", drained.toNostrEvent()?.id)

        // Subsequent relay echo after drain is still suppressed.
        h.engine.rebroadcastRelayEvent(deposit, "u4pruy")
        assertEquals(31, h.broadcasts.size)
    }

    @Test
    fun replayedDepositDoesNotConsumeDepositorRateQuota() {
        val h = Harness(relaysConnected = true)
        h.engine.setEnabled(true)

        val first = h.makeEvent("evt-first")
        val firstCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", first)
        )
        assertTrue(h.engine.handleMeshCarrier(firstCarrier, "peer-a", directedToUs = true))
        // Replay the same event 20 times (exceeding 10/min limit if rate-limited before dedup).
        repeat(20) {
            h.engine.handleMeshCarrier(firstCarrier, "peer-a", directedToUs = true)
        }
        // Depositor should still have 9 remaining slots in this minute.
        val second = h.makeEvent("evt-second")
        val secondCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", second)
        )
        assertTrue(h.engine.handleMeshCarrier(secondCarrier, "peer-a", directedToUs = true))
        assertEquals(2, h.published.size)
    }

    @Test
    fun queuedUplinksRespectPerDepositorQuotaAndFlushOnReconnect() {
        val h = Harness(relaysConnected = false)
        h.engine.setEnabled(true)

        repeat(7) { i ->
            val carrier = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(
                    NostrCarrierPacket.Direction.TO_GATEWAY,
                    "u4pruy",
                    h.makeEvent("evt-q-$i")
                )
            )
            h.engine.handleMeshCarrier(carrier, "peer-a", directedToUs = true)
        }
        // Per-depositor queue cap is 5.
        assertEquals(5, h.engine.queuedUplinkCount)
        assertEquals(5, h.injected.size)

        h.relaysConnected = true
        h.engine.flushQueuedUplinks()
        assertEquals(0, h.engine.queuedUplinkCount)
        assertEquals(5, h.published.size)
    }

    @Test
    fun passiveFromGatewayReceivesWhenDisabledAndRejectsForgedPoisoning() {
        var allowSig = false
        val h = Harness(relaysConnected = false, currentGeohash = "u4pruy", signatureValid = { allowSig })
        assertFalse(h.engine.isEnabled)

        val event = h.makeEvent("evt-downlink-1")
        val carrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_GATEWAY, "u4pruy", event)
        )

        // Forged copy fails signature and must NOT poison meshBroadcastEventIds.
        assertFalse(h.engine.handleMeshCarrier(carrier, "gw-1", directedToUs = false))
        assertTrue(h.injected.isEmpty())

        // Genuine copy arrives later and is accepted.
        allowSig = true
        assertTrue(h.engine.handleMeshCarrier(carrier, "gw-1", directedToUs = false))
        assertEquals(1, h.injected.size)

        // Loop rule 1: if gateway mode is later enabled, a FROM_GATEWAY event is never republished
        // or rebroadcast.
        h.engine.setEnabled(true)
        h.relaysConnected = true
        h.engine.rebroadcastRelayEvent(event, "u4pruy")
        assertTrue(h.broadcasts.isEmpty())
    }

    @Test
    fun downlinkRespectsPerMinuteBudgetAndDrainsBacklogOnTimer() {
        val h = Harness(relaysConnected = true)
        h.engine.setEnabled(true)

        repeat(35) { i ->
            h.engine.rebroadcastRelayEvent(h.makeEvent("evt-dl-$i"), "u4pruy")
        }
        assertEquals(30, h.broadcasts.size)
        assertEquals(5, h.engine.pendingDownlinkCount)
        assertEquals(1, h.scheduledTimers.size)

        // Advance past the 60-second window and fire the drain timer.
        h.nowMs += 61_000L
        h.fireTimers()
        assertEquals(35, h.broadcasts.size)
        assertEquals(0, h.engine.pendingDownlinkCount)
    }

    @Test
    fun rejectsMalformedAddressingWrongKindStaleAndMismatchedGeohash() {
        val h = Harness(relaysConnected = true)
        h.engine.setEnabled(true)

        val good = h.makeEvent("evt-good")
        val toGw = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", good)
        )
        // Broadcast TO_GATEWAY is malformed.
        assertFalse(h.engine.handleMeshCarrier(toGw, "peer-a", directedToUs = false))

        // Directed FROM_GATEWAY is malformed.
        val fromGw = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_GATEWAY, "u4pruy", good)
        )
        assertFalse(h.engine.handleMeshCarrier(fromGw, "peer-a", directedToUs = true))

        // Unsupported kind (e.g. kind 1059 gift wrap) is rejected.
        val dmKind = h.makeEvent("evt-dm", kind = NostrKind.GIFT_WRAP)
        val dmCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", dmKind)
        )
        assertFalse(h.engine.handleMeshCarrier(dmCarrier, "peer-a", directedToUs = true))

        // Stale event (> 15 min) is rejected.
        val stale = h.makeEvent("evt-stale", createdAtSec = ((h.nowMs - 20 * 60_000L) / 1000L).toInt())
        val staleCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", stale)
        )
        assertFalse(h.engine.handleMeshCarrier(staleCarrier, "peer-a", directedToUs = true))

        // Mismatched #g tag is rejected.
        val wrongTag = h.makeEvent("evt-wrong-tag", geohash = "ezs42e")
        val wrongTagCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", wrongTag)
        )
        assertFalse(h.engine.handleMeshCarrier(wrongTagCarrier, "peer-a", directedToUs = true))

        // Invalid Schnorr signature on TO_GATEWAY must return false.
        val badSigHarness = Harness(relaysConnected = true, signatureValid = { false })
        badSigHarness.engine.setEnabled(true)
        assertFalse(badSigHarness.engine.handleMeshCarrier(toGw, "peer-a", directedToUs = true))

        // Disabled gateway returns false for TO_GATEWAY.
        h.engine.setEnabled(false)
        assertFalse(h.engine.handleMeshCarrier(toGw, "peer-a", directedToUs = true))

        assertTrue(h.published.isEmpty())
    }

    @Test
    fun uplinkViaMeshEnforcesLiveLocationConsentThroughTransmissionBoundary() {
        val h = Harness(relaysConnected = false)
        val event = h.makeEvent("evt-live-1")

        // Valid live token succeeds.
        assertTrue(h.engine.uplinkViaMesh(event, "u4pruy", liveLocationToken = 42L))
        assertEquals(1, h.directedSends.size)

        // Revoked token before handoff is rejected without sending.
        h.activeLiveLocationTokens.clear()
        val event2 = h.makeEvent("evt-live-2")
        assertFalse(h.engine.uplinkViaMesh(event2, "u4pruy", liveLocationToken = 42L))
        assertEquals(1, h.directedSends.size)

        // Token revoked right at the mesh transmission boundary is rejected without sending.
        h.activeLiveLocationTokens.add(99L)
        h.revokeTokenAtTransmissionBoundary = true
        val event3 = h.makeEvent("evt-live-3")
        assertFalse(h.engine.uplinkViaMesh(event3, "u4pruy", liveLocationToken = 99L))
        assertEquals(1, h.directedSends.size)

        // Manual/teleported channel (null live token) still uplinks after live revocation.
        val manualEvent = h.makeEvent("evt-manual-1")
        assertTrue(h.engine.uplinkViaMesh(manualEvent, "u4pruy", liveLocationToken = null))
        assertEquals(2, h.directedSends.size)
    }

    @Test
    fun queuedUplinksAreRetainedWhenPublicationFailsUntilRetrySucceeds() {
        val h = Harness(relaysConnected = false, publishSucceeds = false)
        h.engine.setEnabled(true)

        val event = h.makeEvent("evt-retry-1")
        val carrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", event)
        )
        assertTrue(h.engine.handleMeshCarrier(carrier, "peer-a", directedToUs = true))
        assertEquals(1, h.engine.queuedUplinkCount)

        // Relays reconnect while geo-relay directory is still unavailable -> publish returns false.
        h.relaysConnected = true
        h.engine.flushQueuedUplinks()
        assertTrue(h.published.isEmpty())
        assertEquals(1, h.engine.queuedUplinkCount)

        // Directory loads -> subsequent flush succeeds and clears the queue.
        h.publishSucceeds = true
        h.engine.flushQueuedUplinks()
        assertEquals(1, h.published.size)
        assertEquals("evt-retry-1", h.published.first().first.id)
        assertEquals(0, h.engine.queuedUplinkCount)
    }

    @Test
    fun boundedCarrierQueueEnforcesPacketAndByteLimitsAndReleasesOnDrain() = runBlocking {
        val queue = BoundedCarrierQueue<String>(maxPackets = 3, maxBytes = 100)
        assertTrue(queue.tryEnqueue("a", 40))
        assertTrue(queue.tryEnqueue("b", 40))
        // Exceeds byte budget (80 + 30 > 100).
        assertFalse(queue.tryEnqueue("too-big", 30))
        assertEquals(80, queue.currentPendingBytes)
        // Fits within byte budget (80 + 20 == 100) and packet limit (3).
        assertTrue(queue.tryEnqueue("c", 20))
        assertEquals(100, queue.currentPendingBytes)
        // Exceeds packet limit (3).
        assertFalse(queue.tryEnqueue("d", 1))
        assertEquals(100, queue.currentPendingBytes)

        assertEquals("a", queue.receive())
        assertEquals(60, queue.currentPendingBytes)
        assertTrue(queue.tryEnqueue("d", 40))
        assertEquals(100, queue.currentPendingBytes)

        queue.clear()
        assertEquals(0, queue.currentPendingBytes)
    }

    @Test
    fun malformedJsonCarriersWithNullRequiredFieldsAreRejectedCleanly() {
        val h = Harness(relaysConnected = true)
        h.engine.setEnabled(true)

        val bridgeEngine = BridgeEngine(
            deps = object : BridgeEngine.Dependencies {
                override fun publishToCellRelays(
                    event: NostrEvent,
                    cell: String,
                    liveLocationToken: Long?,
                    isLocalOutbound: Boolean
                ) = true
                override fun openRendezvousSubscription(cells: Set<String>, liveLocationToken: Long?) = true
                override fun closeRendezvousSubscription() {}
                override fun isRelaysConnected() = true
                override fun ownLocationCell(): Pair<String, Long?>? = "u4pruy" to null
                override fun requestLocationFix() {}
                override fun meshAdvertisedCell(): String? = null
                override fun availableBridgePeers(): List<String> = emptyList()
                override fun sendCarrierToPeer(payload: ByteArray, peerId: String) = true
                override fun broadcastCarrierToMesh(payload: ByteArray) {}
                override fun injectInboundBridgeMessage(message: InboundBridgeMessage) = true
                override fun removeInjectedBridgeMessage(eventId: String) {}
                override fun isInjectedBridgeMessagePresent(eventId: String) = false
                override fun isRadioMessagePresent(stableMessageId: String) = false
                override fun deriveBridgeIdentity(cell: String): NostrIdentity? = null
                override fun onStateChanged(state: BridgeUiState) {}
                override fun onActiveCellChanged(
                    cell: String?,
                    liveLocationToken: Long?,
                    announce: Boolean
                ) {}
            },
            nowMs = { h.nowMs },
            verifySignature = { true }
        )
        bridgeEngine.setEnabled(true)

        val malformedPayloads = listOf(
            """{"created_at":1700000000}""",
            """{"id":"e1","pubkey":"p1","created_at":1700000000,"kind":20000,"content":"hi","sig":"s1"}""",
            """{"pubkey":"p1","created_at":1700000000,"kind":20000,"tags":[["g","u4pruy"]],"content":"hi","sig":"s1"}""",
            """{"id":"  ","pubkey":"p1","created_at":1700000000,"kind":20000,"tags":[["g","u4pruy"]],"content":"hi","sig":"s1"}""",
            """{"id":"e1","created_at":1700000000,"kind":20000,"tags":[["g","u4pruy"]],"content":"hi","sig":"s1"}""",
            """{"id":"e1","pubkey":"p1","created_at":1700000000,"kind":20000,"tags":[["g","u4pruy"]],"sig":"s1"}""",
            """{"id":"e1","pubkey":"p1","created_at":1700000000,"kind":20000,"tags":[["g","u4pruy"]],"content":"hi"}""",
            """{"id":"e1","pubkey":"p1","created_at":1700000000,"kind":20000,"tags":null,"content":"hi","sig":"s1"}""",
            """{"id":"e1","pubkey":"p1","created_at":1700000000,"kind":20000,"tags":[null],"content":"hi","sig":"s1"}""",
            """{"id":"e1","pubkey":"p1","created_at":1700000000,"kind":20000,"tags":[["g",null]],"content":"hi","sig":"s1"}"""
        )

        for (json in malformedPayloads) {
            val bytes = json.toByteArray(Charsets.UTF_8)
            val fromGw = requireNotNull(
                NostrCarrierPacket.create(NostrCarrierPacket.Direction.FROM_GATEWAY, "u4pruy", bytes)
            )
            val fromBridge = requireNotNull(
                NostrCarrierPacket.create(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", bytes)
            )
            assertNull("Expected null NostrEvent for malformed JSON: $json", fromGw.toNostrEvent())
            assertFalse(h.engine.handleMeshCarrier(fromGw, "peer-a", directedToUs = false))
            assertFalse(bridgeEngine.handleMeshCarrier(fromBridge, "peer-a", directedToUs = false))
        }

        // Empty content string is still allowed (e.g. kind-20001 presence events).
        val validEmptyContent =
            """{"id":"e-pres","pubkey":"p1","created_at":1700000000,"kind":20001,"tags":[["r","u4pruy"]],"content":"","sig":"s1"}"""
        val validPacket = requireNotNull(
            NostrCarrierPacket.create(
                NostrCarrierPacket.Direction.FROM_BRIDGE,
                "u4pruy",
                validEmptyContent.toByteArray(Charsets.UTF_8)
            )
        )
        assertNotNull(validPacket.toNostrEvent())
        assertTrue(h.injected.isEmpty())
    }

    @Test
    fun forgedUplinksWithVictimSenderIdDoNotExhaustVictimRateBudget() {
        var sigValid = false
        val h = Harness(relaysConnected = true, signatureValid = { sigValid })
        h.engine.setEnabled(true)

        // Attacker floods 20 forged TO_GATEWAY packets claiming victim's unsigned senderID.
        repeat(20) { i ->
            val forged = h.makeEvent("evt-forged-$i")
            val carrier = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", forged)
            )
            assertFalse(h.engine.handleMeshCarrier(carrier, "victim-peer", directedToUs = true))
        }
        assertTrue(h.published.isEmpty())

        // Legitimate victim still has their full 10/min uplink quota intact.
        sigValid = true
        repeat(10) { i ->
            val legit = h.makeEvent("evt-legit-$i")
            val carrier = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", legit)
            )
            assertTrue(h.engine.handleMeshCarrier(carrier, "victim-peer", directedToUs = true))
        }
        assertEquals(10, h.published.size)

        // Valid signed burst beyond 10/min is still rate-limited.
        val eleventh = h.makeEvent("evt-legit-10")
        val eleventhCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", eleventh)
        )
        assertFalse(h.engine.handleMeshCarrier(eleventhCarrier, "victim-peer", directedToUs = true))
        assertEquals(10, h.published.size)
    }

    @Test
    fun verifyDirectedCarrierForRelayVerifiesWithoutDepositingEvenWhenDisabled() {
        var sigValid = true
        val h = Harness(relaysConnected = true, signatureValid = { sigValid })
        assertFalse(h.engine.isEnabled)

        val validEvent = h.makeEvent("evt-relay-ok")
        val toGw = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", validEvent)
        )
        assertTrue(h.engine.verifyDirectedCarrierForRelay(toGw))
        // Must NOT deposit, publish, broadcast, or inject locally.
        assertTrue(h.published.isEmpty())
        assertTrue(h.broadcasts.isEmpty())
        assertTrue(h.injected.isEmpty())
        assertEquals(0L, h.engine.uplinksAccepted)
        assertEquals(0, h.engine.queuedUplinkCount)

        // Invalid signature on a fresh event fails closed without poisoning dedup state.
        val badSigEvent = h.makeEvent("evt-relay-bad-sig")
        val badSigCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", badSigEvent)
        )
        sigValid = false
        assertFalse(h.engine.verifyDirectedCarrierForRelay(badSigCarrier))
        sigValid = true
        assertTrue(h.engine.verifyDirectedCarrierForRelay(badSigCarrier))

        // Broadcast direction (FROM_GATEWAY) fails closed.
        val fromGw = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_GATEWAY, "u4pruy", validEvent)
        )
        assertFalse(h.engine.verifyDirectedCarrierForRelay(fromGw))

        // Unsupported kind, mismatched #g tag, and stale event fail closed.
        val badKind = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(
                NostrCarrierPacket.Direction.TO_GATEWAY,
                "u4pruy",
                h.makeEvent("evt-relay-dm", kind = NostrKind.GIFT_WRAP)
            )
        )
        assertFalse(h.engine.verifyDirectedCarrierForRelay(badKind))

        val wrongTag = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(
                NostrCarrierPacket.Direction.TO_GATEWAY,
                "u4pruy",
                h.makeEvent("evt-relay-wrong-tag", geohash = "ezs42e")
            )
        )
        assertFalse(h.engine.verifyDirectedCarrierForRelay(wrongTag))

        val stale = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(
                NostrCarrierPacket.Direction.TO_GATEWAY,
                "u4pruy",
                h.makeEvent("evt-relay-stale", createdAtSec = ((h.nowMs - 20 * 60_000L) / 1000L).toInt())
            )
        )
        assertFalse(h.engine.verifyDirectedCarrierForRelay(stale))
    }

    @Test
    fun verifyDirectedCarrierForRelayDeduplicatesReplaysAndRejectsSeenMeshOrPublishedEvents() {
        var sigValid = true
        val h = Harness(relaysConnected = true, signatureValid = { sigValid })
        h.engine.setEnabled(true)

        // 1. Forged carrier fails signature and does NOT poison relayedDirectedEventIds.
        val replayEvent = h.makeEvent("evt-gw-replay")
        val replayCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", replayEvent)
        )
        sigValid = false
        assertFalse(h.engine.verifyDirectedCarrierForRelay(replayCarrier))

        // 2. Genuine carrier relays ONCE; subsequent replay is rejected.
        sigValid = true
        assertTrue(h.engine.verifyDirectedCarrierForRelay(replayCarrier))
        assertFalse(h.engine.verifyDirectedCarrierForRelay(replayCarrier))

        // 3. Event already received via FROM_GATEWAY (meshBroadcastEventIds) is rejected.
        val broadcastEvent = h.makeEvent("evt-gw-already-broadcast")
        val fromGw = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_GATEWAY, "u4pruy", broadcastEvent)
        )
        assertTrue(h.engine.handleMeshCarrier(fromGw, "gw-peer", directedToUs = false))
        val toGwDupOfBroadcast = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", broadcastEvent)
        )
        assertFalse(h.engine.verifyDirectedCarrierForRelay(toGwDupOfBroadcast))

        // 4. Event already published via TO_GATEWAY deposit (publishedEventIds) is rejected.
        val depositEvent = h.makeEvent("evt-gw-already-published")
        val depositCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruy", depositEvent)
        )
        assertTrue(h.engine.handleMeshCarrier(depositCarrier, "mesh-peer", directedToUs = true))
        assertFalse(h.engine.verifyDirectedCarrierForRelay(depositCarrier))

        // 5. wipe() resets relayedDirectedEventIds.
        h.engine.wipe()
        assertTrue(h.engine.verifyDirectedCarrierForRelay(replayCarrier))
    }

    @Test
    fun placeFeedNoteReactionAndDeletionUplinkDepositAndInjectIntoOpenPlaceFeed() {
        val targetHex = "aa".repeat(32)
        val h = Harness(
            relaysConnected = true,
            currentGeohash = null, // User is on #mesh chat, NOT a geohash chat channel
            activePlaceFeedGeohashes = setOf("u4pruydq", "u4pruydr")
        )
        h.engine.setEnabled(true)

        val post = h.makeEvent(
            id = "pf-post-1",
            geohash = "u4pruydq",
            kind = NostrKind.TEXT_NOTE,
            content = "Synthetic harbor trail open"
        )
        val reaction = h.makeEvent(
            id = "pf-react-1",
            geohash = "u4pruydr",
            kind = NostrKind.REACTION,
            content = "🔥",
            extraTags = listOf(listOf("e", targetHex))
        )
        val deletion = h.makeEvent(
            id = "pf-del-1",
            geohash = "u4pruydq",
            kind = NostrKind.DELETION,
            content = "",
            extraTags = listOf(listOf("e", targetHex))
        )

        listOf(post to "u4pruydq", reaction to "u4pruydr", deletion to "u4pruydq").forEach { (ev, cell) ->
            val carrier = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, cell, ev)
            )
            assertTrue(h.engine.handleMeshCarrier(carrier, "peer-a", directedToUs = true))
        }

        assertEquals(listOf("pf-post-1", "pf-react-1", "pf-del-1"), h.published.map { it.first.id })
        assertEquals(listOf("u4pruydq", "u4pruydr", "u4pruydq"), h.published.map { it.second })
        // Injected into Place Feed (never geohash chat), even though currentGeohash == null.
        assertTrue(h.injected.isEmpty())
        assertEquals(listOf("pf-post-1", "pf-react-1", "pf-del-1"), h.injectedPlaceFeed.map { it.first.id })
        assertEquals(3, h.broadcasts.size)

        // Relay echoes of all three published events are suppressed by loop rules.
        h.engine.rebroadcastRelayEvent(post, "u4pruydq", signatureAlreadyVerified = true)
        h.engine.rebroadcastRelayEvent(reaction, "u4pruydr", signatureAlreadyVerified = true)
        h.engine.rebroadcastRelayEvent(deletion, "u4pruydq", signatureAlreadyVerified = true)
        assertEquals(3, h.broadcasts.size)
    }

    @Test
    fun placeFeedPassiveDownlinkInjectsOnlyWhenPlaceFeedIsOpenOnMatchingCell() {
        val targetHex = "bb".repeat(32)
        val h = Harness(
            relaysConnected = false,
            currentGeohash = "u4pruydq", // Geohash chat open, Place Feed closed
            activePlaceFeedGeohashes = emptySet()
        )

        val closedPost = h.makeEvent(
            id = "pf-closed-1",
            geohash = "u4pruydq",
            kind = NostrKind.TEXT_NOTE,
            content = "Should not inject while Place Feed closed"
        )
        val closedCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_GATEWAY, "u4pruydq", closedPost)
        )
        assertTrue(h.engine.handleMeshCarrier(closedCarrier, "gw-1", directedToUs = false))
        assertTrue(h.injected.isEmpty())
        assertTrue(h.injectedPlaceFeed.isEmpty())

        // Open Place Feed on u4pruydq + neighbor u4pruydr: a replayed copy of closedPost now injects
        // even though meshBroadcastEventIds already tracks it for Rule 1 loop prevention.
        h.activePlaceFeedGeohashes = setOf("u4pruydq", "u4pruydr")
        val receivedBeforeReplay = h.engine.downlinksReceived
        assertTrue(h.engine.handleMeshCarrier(closedCarrier, "gw-2", directedToUs = false))
        assertEquals(receivedBeforeReplay, h.engine.downlinksReceived)
        assertEquals(listOf("pf-closed-1" to "u4pruydq"), h.injectedPlaceFeed.map { it.first.id to it.second })

        val neighborReaction = h.makeEvent(
            id = "pf-open-react-1",
            geohash = "u4pruydr",
            kind = NostrKind.REACTION,
            content = "+",
            extraTags = listOf(listOf("e", targetHex))
        )
        val reactionCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_GATEWAY, "u4pruydr", neighborReaction)
        )
        assertTrue(h.engine.handleMeshCarrier(reactionCarrier, "gw-1", directedToUs = false))
        assertEquals(
            listOf("pf-closed-1" to "u4pruydq", "pf-open-react-1" to "u4pruydr"),
            h.injectedPlaceFeed.map { it.first.id to it.second }
        )

        // Loop Rule 1: if gateway mode turns on later, FROM_GATEWAY Place Feed events never rebroadcast.
        h.engine.setEnabled(true)
        h.relaysConnected = true
        h.engine.rebroadcastRelayEvent(closedPost, "u4pruydq", signatureAlreadyVerified = true)
        h.engine.rebroadcastRelayEvent(neighborReaction, "u4pruydr", signatureAlreadyVerified = true)
        assertTrue(h.broadcasts.isEmpty())
    }

    @Test
    fun placeFeedValidatesStructureFreshnessAndNip40ExpirationAcrossUplinkAndDownlink() {
        val targetHex = "cc".repeat(32)
        val h = Harness(
            relaysConnected = true,
            activePlaceFeedGeohashes = setOf("u4pruydq")
        )
        h.engine.setEnabled(true)
        val nowSec = (h.nowMs / 1000L).toInt()

        // Invalid reaction (non-emoji text) rejected before signature verification.
        val badReactionText = h.makeEvent(
            id = "pf-bad-react-text",
            geohash = "u4pruydq",
            kind = NostrKind.REACTION,
            content = "not-an-emoji",
            extraTags = listOf(listOf("e", targetHex))
        )
        // Invalid reaction (missing e tag) rejected.
        val badReactionNoE = h.makeEvent(
            id = "pf-bad-react-no-e",
            geohash = "u4pruydq",
            kind = NostrKind.REACTION,
            content = "🔥"
        )
        // Invalid deletion (missing valid 64-hex e tag) rejected.
        val badDeletionShortE = h.makeEvent(
            id = "pf-bad-del-short-e",
            geohash = "u4pruydq",
            kind = NostrKind.DELETION,
            content = "",
            extraTags = listOf(listOf("e", "abcd"))
        )
        // Invalid deletion (no g tag) rejected.
        val badDeletionNoG = NostrEvent(
            id = "pf-bad-del-no-g",
            pubkey = "11".repeat(32),
            createdAt = nowSec,
            kind = NostrKind.DELETION,
            tags = listOf(listOf("e", targetHex)),
            content = "",
            sig = "22".repeat(64)
        )
        // Expired NIP-40 post rejected on both uplink and downlink.
        val expiredPost = h.makeEvent(
            id = "pf-expired",
            geohash = "u4pruydq",
            kind = NostrKind.TEXT_NOTE,
            content = "Already expired",
            extraTags = listOf(listOf("expiration", (nowSec - 10).toString()))
        )
        // 2-hour-old post: rejected on TO_GATEWAY (> 15 min) but accepted on FROM_GATEWAY (<= 24h).
        val twoHourOldPost = h.makeEvent(
            id = "pf-2h-old",
            geohash = "u4pruydq",
            kind = NostrKind.TEXT_NOTE,
            createdAtSec = nowSec - 2 * 3600,
            content = "Posted two hours ago"
        )
        // 25-hour-old post: rejected on FROM_GATEWAY (> 24h).
        val tooOldPost = h.makeEvent(
            id = "pf-25h-old",
            geohash = "u4pruydq",
            kind = NostrKind.TEXT_NOTE,
            createdAtSec = nowSec - 25 * 3600,
            content = "Too old for downlink"
        )
        // 20-minute-future post: rejected on FROM_GATEWAY (> 15m future skew).
        val futurePost = h.makeEvent(
            id = "pf-future",
            geohash = "u4pruydq",
            kind = NostrKind.TEXT_NOTE,
            createdAtSec = nowSec + 20 * 60,
            content = "Far future"
        )
        // Unsupported kind (Blossom auth 24242, presence 20001) rejected.
        val blossomAuth = h.makeEvent(id = "pf-blossom", geohash = "u4pruydq", kind = NostrKind.BLOSSOM_AUTH)
        val presence = h.makeEvent(id = "pf-presence", geohash = "u4pruydq", kind = NostrKind.GEOHASH_PRESENCE)

        val rejectedUplinks = listOf(
            badReactionText, badReactionNoE, badDeletionShortE, badDeletionNoG,
            expiredPost, twoHourOldPost, blossomAuth, presence
        )
        for (ev in rejectedUplinks) {
            val carrier = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruydq", ev)
            )
            h.engine.handleMeshCarrier(carrier, "peer-a", directedToUs = true)
        }
        assertTrue(h.published.isEmpty())

        // Downlink rejects expired, >24h old, and >15m future, while accepting 2h-old Place Feed note.
        h.engine.rebroadcastRelayEvent(expiredPost, "u4pruydq", signatureAlreadyVerified = true)
        h.engine.rebroadcastRelayEvent(tooOldPost, "u4pruydq", signatureAlreadyVerified = true)
        h.engine.rebroadcastRelayEvent(futurePost, "u4pruydq", signatureAlreadyVerified = true)
        assertTrue(h.broadcasts.isEmpty())

        h.engine.rebroadcastRelayEvent(twoHourOldPost, "u4pruydq", signatureAlreadyVerified = true)
        assertEquals(1, h.broadcasts.size)

        // Receiver accepts the 2h-old FROM_GATEWAY carrier and rejects the expired/too-old ones.
        val twoHourCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_GATEWAY, "u4pruydq", twoHourOldPost)
        )
        val expiredCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_GATEWAY, "u4pruydq", expiredPost)
        )
        val tooOldCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_GATEWAY, "u4pruydq", tooOldPost)
        )
        assertFalse(h.engine.handleMeshCarrier(expiredCarrier, "gw-1", directedToUs = false))
        assertFalse(h.engine.handleMeshCarrier(tooOldCarrier, "gw-1", directedToUs = false))
        assertTrue(h.engine.handleMeshCarrier(twoHourCarrier, "gw-1", directedToUs = false))
        assertEquals(listOf("pf-2h-old"), h.injectedPlaceFeed.map { it.first.id })
    }

    @Test
    fun queuedPlaceFeedUplinkAndDownlinkDropOnNip40ExpiryOrLiveTokenRevocation() {
        val h = Harness(relaysConnected = false)
        h.engine.setEnabled(true)
        val nowSec = (h.nowMs / 1000L).toInt()

        // 1. Queued TO_GATEWAY uplink that expires before relays reconnect is dropped on flush.
        val expiringPost = h.makeEvent(
            id = "pf-expire-in-queue",
            geohash = "u4pruydq",
            kind = NostrKind.TEXT_NOTE,
            content = "Short-lived post",
            extraTags = listOf(listOf("expiration", (nowSec + 30).toString()))
        )
        val carrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_GATEWAY, "u4pruydq", expiringPost)
        )
        assertTrue(h.engine.handleMeshCarrier(carrier, "peer-a", directedToUs = true))
        assertEquals(1, h.engine.queuedUplinkCount)

        h.nowMs += 45_000L
        h.relaysConnected = true
        h.engine.flushQueuedUplinks()
        assertEquals(0, h.engine.queuedUplinkCount)
        assertTrue(h.published.isEmpty())

        // 2. Queued live-derived FROM_GATEWAY downlink is suppressed if live consent is revoked before drain.
        // Saturate the 30/min downlink budget first (1 broadcast already emitted above from the accepted deposit).
        repeat(29) { i ->
            h.engine.rebroadcastRelayEvent(
                h.makeEvent("pf-fill-$i", geohash = "u4pruydq", kind = NostrKind.TEXT_NOTE),
                "u4pruydq",
                signatureAlreadyVerified = true
            )
        }
        assertEquals(30, h.broadcasts.size)

        val livePost = h.makeEvent("pf-live-queued", geohash = "u4pruydq", kind = NostrKind.TEXT_NOTE)
        h.engine.rebroadcastRelayEvent(
            livePost,
            "u4pruydq",
            signatureAlreadyVerified = true,
            liveLocationToken = 42L
        )
        assertEquals(1, h.engine.pendingDownlinkCount)

        // Revoke live location before the drain timer fires.
        h.activeLiveLocationTokens.clear()
        h.nowMs += 61_000L
        h.fireTimers()
        assertEquals(0, h.engine.pendingDownlinkCount)
        assertEquals(30, h.broadcasts.size)
    }

    @Test
    fun offlinePlaceFeedUplinkRejectsDuplicateReUplinkAndExpiredEvent() {
        val h = Harness(relaysConnected = false)
        val nowSec = (h.nowMs / 1000L).toInt()

        val expired = h.makeEvent(
            id = "pf-local-expired",
            geohash = "u4pruydq",
            kind = NostrKind.TEXT_NOTE,
            extraTags = listOf(listOf("expiration", (nowSec - 1).toString()))
        )
        assertFalse(h.engine.uplinkViaMesh(expired, "u4pruydq"))
        assertTrue(h.directedSends.isEmpty())

        val fresh = h.makeEvent(id = "pf-local-fresh", geohash = "u4pruydq", kind = NostrKind.TEXT_NOTE)
        assertTrue(h.engine.uplinkViaMesh(fresh, "u4pruydq"))
        assertEquals(1, h.directedSends.size)
        // Rule 2: already-uplinked event is never re-uplinked.
        assertFalse(h.engine.uplinkViaMesh(fresh, "u4pruydq"))
        assertEquals(1, h.directedSends.size)
    }
}
