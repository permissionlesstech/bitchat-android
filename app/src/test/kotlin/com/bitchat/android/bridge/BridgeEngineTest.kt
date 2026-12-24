package com.bitchat.android.bridge

import com.bitchat.android.geohash.Geohash
import com.bitchat.android.mesh.BridgeOutboundPolicy
import com.bitchat.android.model.MeshMessageIdentity
import com.bitchat.android.model.NostrCarrierPacket
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.nostr.protocol.NostrProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeEngineTest {

    private class Harness(
        var nowMs: Long = 1_700_000_000_000L,
        var relaysConnected: Boolean = true,
        var ownLocation: Pair<String, Long?>? = "u4pruy" to 42L,
        var meshAdvertisedCell: String? = null,
        var bridgePeers: List<String> = listOf("1122334455667788"),
        var subscriptionOpens: Boolean = true,
        var publishSucceeds: Boolean = true,
        var signatureValid: (NostrEvent) -> Boolean = { true },
        var livePolicyOverride: BridgeOutboundPolicy? = null,
        var liveConsentActive: Boolean = true,
        var spamPredicate: (InboundBridgeMessage) -> Boolean = { false }
    ) {
        val ownIdentity: NostrIdentity = NostrIdentity.fromSeed("bridge-own-test-seed")
        val remoteIdentity: NostrIdentity = NostrIdentity.fromSeed("bridge-remote-test-seed")

        val published = mutableListOf<Triple<NostrEvent, String, Long?>>()
        val publishedLocalOutboundFlags = mutableListOf<Boolean>()
        val openedSubs = mutableListOf<Pair<Set<String>, Long?>>()
        var closedSubs = 0
        var locationFixRequests = 0
        val directedSends = mutableListOf<Pair<String, ByteArray>>()
        val broadcasts = mutableListOf<ByteArray>()
        val timeline = mutableListOf<InboundBridgeMessage>()
        val removedIds = mutableListOf<String>()
        val radioMessages = mutableSetOf<String>()
        val activeCellChanges = mutableListOf<String?>()
        val derivedCells = mutableListOf<String>()
        val blockedPubkeys = mutableSetOf<String>()
        val scheduledTimers = mutableListOf<Pair<Long, () -> Unit>>()
        var latestState: BridgeUiState = BridgeUiState()

        val engine = BridgeEngine(
            deps = object : BridgeEngine.Dependencies {
                override fun publishToCellRelays(
                    event: NostrEvent,
                    cell: String,
                    liveLocationToken: Long?,
                    isLocalOutbound: Boolean
                ): Boolean {
                    if (!publishSucceeds) return false
                    published += Triple(event, cell, liveLocationToken)
                    publishedLocalOutboundFlags += isLocalOutbound
                    return true
                }
                override fun openRendezvousSubscription(
                    cells: Set<String>,
                    liveLocationToken: Long?
                ): Boolean {
                    openedSubs += cells to liveLocationToken
                    return subscriptionOpens
                }
                override fun closeRendezvousSubscription() {
                    closedSubs++
                }
                override fun isRelaysConnected(): Boolean = relaysConnected
                override fun ownLocationCell(): Pair<String, Long?>? = ownLocation
                override fun requestLocationFix() {
                    locationFixRequests++
                }
                override fun meshAdvertisedCell(): String? = meshAdvertisedCell
                override fun availableBridgePeers(): List<String> = bridgePeers
                override fun sendCarrierToPeer(payload: ByteArray, peerId: String): Boolean {
                    directedSends += peerId to payload
                    return true
                }
                override fun broadcastCarrierToMesh(payload: ByteArray) {
                    broadcasts += payload
                }
                override fun injectInboundBridgeMessage(message: InboundBridgeMessage): Boolean {
                    if (spamPredicate(message)) return false
                    timeline += message
                    return true
                }
                override fun removeInjectedBridgeMessage(eventId: String) {
                    removedIds += eventId
                    timeline.removeAll { it.messageID == eventId }
                }
                override fun isInjectedBridgeMessagePresent(eventId: String): Boolean =
                    timeline.any { it.messageID == eventId }
                override fun isRadioMessagePresent(stableMessageId: String): Boolean =
                    stableMessageId in radioMessages
                override fun isSenderBlocked(pubkeyHex: String): Boolean =
                    blockedPubkeys.any { it.equals(pubkeyHex, ignoreCase = true) }
                override fun deriveBridgeIdentity(cell: String): NostrIdentity {
                    derivedCells += cell
                    return ownIdentity
                }
                override fun onStateChanged(state: BridgeUiState) {
                    latestState = state
                }
                override fun onActiveCellChanged(
                    cell: String?,
                    liveLocationToken: Long?,
                    announce: Boolean
                ) {
                    activeCellChanges += cell
                }
                override fun liveOutboundPolicy(): BridgeOutboundPolicy? = livePolicyOverride
                override fun runWithLiveLocationConsent(
                    liveLocationToken: Long?,
                    action: () -> Boolean
                ): Boolean {
                    if (liveLocationToken != null && !liveConsentActive) return false
                    return action()
                }
            },
            nowMs = { nowMs },
            verifySignature = { signatureValid(it) },
            scheduleTimer = { delayMs, action -> scheduledTimers += delayMs to action },
            jitterDelayMs = { 500L }
        )

        fun remoteMeshEvent(
            content: String = "hello from remote island",
            cell: String = "u4pruy",
            nickname: String? = "bob",
            meshSenderId: String? = null,
            meshTimestampMs: Long? = null
        ): NostrEvent = NostrProtocol.createBridgeMeshEvent(
            content = content,
            cell = cell,
            senderIdentity = remoteIdentity,
            nickname = nickname,
            meshSenderId = meshSenderId,
            meshTimestampMs = meshTimestampMs,
            createdAtSeconds = (nowMs / 1000L).toInt()
        )

        fun fireTimers() {
            val pending = scheduledTimers.toList()
            scheduledTimers.clear()
            pending.forEach { it.second() }
        }
    }

    @Test
    fun enableOpensNeighborRingAndPublishesPresence() {
        val h = Harness()
        h.engine.setEnabled(true)

        assertEquals("u4pruy", h.engine.activeCell)
        val expectedRing = setOf("u4pruy") + Geohash.neighborsSamePrecision("u4pruy")
        assertEquals(expectedRing, h.engine.activeSubscribedCells)
        assertEquals(1, h.openedSubs.size)
        assertEquals(42L, h.openedSubs.first().second)
        // Presence heartbeat published once.
        assertEquals(1, h.published.size)
        assertEquals(NostrKind.GEOHASH_PRESENCE, h.published.first().first.kind)
    }

    @Test
    fun sendTimePolicyPreventsLateOptInLeakAndLateOptOutBlocksPublication() {
        val h = Harness()
        // Case 1: Composed while disabled, then enabled before bridgeOutgoing executes.
        val deniedAtSend = h.engine.currentOutboundPolicy()
        h.engine.setEnabled(true)
        h.published.clear()
        assertFalse(
            h.engine.bridgeOutgoing("secret nearby", "aabbccdd11223344", h.nowMs, "alice", deniedAtSend)
        )
        assertTrue(h.published.isEmpty())

        // Case 2: Composed while nearbyOnly = true, then nearbyOnly turned off.
        h.engine.setNearbyOnly(true)
        val nearbySnapshot = h.engine.currentOutboundPolicy()
        h.engine.setNearbyOnly(false)
        assertFalse(
            h.engine.bridgeOutgoing("radio only", "aabbccdd11223344", h.nowMs, "alice", nearbySnapshot)
        )
        assertTrue(h.published.isEmpty())

        // Case 3: Composed while allowed, then disabled before bridgeOutgoing executes.
        val allowedSnapshot = h.engine.currentOutboundPolicy()
        h.engine.setEnabled(false)
        assertFalse(
            h.engine.bridgeOutgoing("cancelled", "aabbccdd11223344", h.nowMs, "alice", allowedSnapshot)
        )
        assertTrue(h.published.isEmpty())
    }

    @Test
    fun offlineOutgoingMessageUplinksViaToBridgeCarrier() {
        val h = Harness(relaysConnected = false, ownLocation = null, meshAdvertisedCell = "u4pruy")
        h.engine.setEnabled(true)

        val policy = h.engine.currentOutboundPolicy()
        assertTrue(
            h.engine.bridgeOutgoing("cross the bridge", "aabbccdd11223344", h.nowMs, "alice", policy)
        )
        assertEquals(1, h.directedSends.size)
        val decoded = requireNotNull(NostrCarrierPacket.decode(h.directedSends.first().second))
        assertEquals(NostrCarrierPacket.Direction.TO_BRIDGE, decoded.direction)
        assertEquals("u4pruy", decoded.geohash)
        assertEquals("cross the bridge", decoded.toNostrEvent()?.content)
    }

    @Test
    fun radioWinsReconciliationHandlesBothArrivalOrdersAndCancelsPendingDownlink() {
        val h = Harness()
        h.engine.setEnabled(true)
        h.published.clear()

        val senderId = "0011223344556677"
        val ts = h.nowMs
        val content = "same message over radio and bridge"
        val stableId = MeshMessageIdentity.stableID(senderId, ts, content)

        // Bridge copy wins race first.
        val bridgedEvent = h.remoteMeshEvent(
            content = content,
            meshSenderId = senderId,
            meshTimestampMs = ts
        )
        h.engine.handleRendezvousEvent(bridgedEvent)
        assertEquals(1, h.timeline.size)
        assertEquals(1, h.engine.pendingDownlinkCount)

        // Authenticated radio copy arrives during the jitter window: removes bridge alias AND
        // cancels the pending downlink so no BLE airtime is wasted!
        h.engine.onAuthenticatedRadioMessage(stableId)
        assertTrue(h.timeline.isEmpty())
        assertEquals(listOf(bridgedEvent.id), h.removedIds)
        assertEquals(0, h.engine.pendingDownlinkCount)
        h.fireTimers()
        assertTrue(h.broadcasts.isEmpty())

        // Radio first, bridge second: bridge copy is suppressed immediately.
        val secondTs = h.nowMs + 1_000L
        val secondStable = MeshMessageIdentity.stableID(senderId, secondTs, "radio first")
        h.engine.onAuthenticatedRadioMessage(secondStable)
        val secondBridged = h.remoteMeshEvent(
            content = "radio first",
            meshSenderId = senderId,
            meshTimestampMs = secondTs
        )
        h.engine.handleRendezvousEvent(secondBridged)
        assertTrue(h.timeline.isEmpty())
        assertEquals(0, h.engine.pendingDownlinkCount)
    }

    @Test
    fun multiGatewayJitterSuppressesDuplicateBroadcastWhenPeerBroadcastLandsFirst() {
        val h = Harness()
        h.engine.setEnabled(true)

        val remote = h.remoteMeshEvent("across town")
        h.engine.handleRendezvousEvent(remote)
        assertEquals(1, h.engine.pendingDownlinkCount)
        assertTrue(h.scheduledTimers.any { it.first == 500L })

        // Another gateway's FROM_BRIDGE broadcast arrives before our jitter timer fires.
        val peerCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", remote)
        )
        assertTrue(h.engine.handleMeshCarrier(peerCarrier, "gw-peer", directedToUs = false))

        // When our jitter timer fires, our downlink stands down.
        h.fireTimers()
        assertTrue(h.broadcasts.isEmpty())
    }

    @Test
    fun passiveFromBridgeReceptionWorksWhileToggleIsOff() {
        val h = Harness(relaysConnected = false, ownLocation = null)
        assertFalse(h.engine.isEnabled)

        val remote = h.remoteMeshEvent("hello offline observer", nickname = "carol")
        val carrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", remote)
        )
        assertTrue(h.engine.handleMeshCarrier(carrier, "gw-peer", directedToUs = false))
        assertEquals(1, h.timeline.size)
        assertEquals("carol#${h.remoteIdentity.publicKeyHex.takeLast(4)}", h.timeline.first().senderNickname)
        assertEquals(1, h.latestState.participants.size)
    }

    @Test
    fun liveLocationRevocationClosesLiveSubscriptionImmediately() {
        val h = Harness(ownLocation = "u4pruy" to 99L, meshAdvertisedCell = null)
        h.engine.setEnabled(true)
        assertEquals("u4pruy", h.engine.activeCell)
        assertEquals(1, h.openedSubs.size)

        h.ownLocation = null
        h.engine.onLiveLocationRevoked()
        assertNull(h.engine.activeCell)
        assertTrue(h.engine.activeSubscribedCells.isEmpty())
        assertTrue(h.closedSubs >= 1)
    }

    @Test
    fun emptyGeoRelayLookupRecoversOnRelayDirectoryRefresh() {
        val h = Harness(subscriptionOpens = false)
        h.engine.setEnabled(true)
        assertEquals("u4pruy", h.engine.activeCell)
        assertTrue(h.engine.activeSubscribedCells.isEmpty())

        h.subscriptionOpens = true
        h.engine.onRelayDirectoryRefreshed()
        assertTrue("u4pruy" in h.engine.activeSubscribedCells)
    }

    @Test
    fun rejectsShortAndInvalidGeohashCells() {
        assertNull(GeohashValidation.canonicalBridgeCell("u4pr")) // < 6 chars
        assertNull(GeohashValidation.canonicalBridgeCell("u4prua")) // 'a' invalid base32
        assertEquals("u4pruy", GeohashValidation.canonicalBridgeCell("U4PRUY99"))
    }

    @Test
    fun ownEventRecognizedByDerivedPubkeyEvenAfterRestart() {
        val h = Harness()
        h.engine.setEnabled(true)
        h.published.clear()

        // Event signed by our own derived key (simulating relay backfill after app restart).
        val ownBackfill = NostrProtocol.createBridgeMeshEvent(
            content = "my own pre-restart message",
            cell = "u4pruy",
            senderIdentity = h.ownIdentity,
            nickname = "me",
            createdAtSeconds = (h.nowMs / 1000L).toInt()
        )
        h.engine.handleRendezvousEvent(ownBackfill)
        assertTrue(h.timeline.isEmpty())
        assertTrue(h.latestState.participants.isEmpty())
        assertEquals(0, h.engine.pendingDownlinkCount)
    }

    @Test
    fun wipeClearsStateParticipantsAndClosesSubscriptions() {
        val h = Harness()
        h.engine.setEnabled(true)
        h.engine.handleRendezvousEvent(h.remoteMeshEvent("hi"))
        assertEquals(1, h.latestState.participants.size)

        h.engine.wipe()
        assertFalse(h.engine.isEnabled)
        assertNull(h.engine.activeCell)
        assertTrue(h.latestState.participants.isEmpty())
        assertTrue(h.engine.activeSubscribedCells.isEmpty())
        assertEquals(0, h.engine.pendingDownlinkCount)
    }

    @Test
    fun liveAtomicOutboundPolicyRevocationBlocksQueuedBridgeOutgoingBeforeEngineToggleRuns() {
        val h = Harness(relaysConnected = true)
        h.engine.setEnabled(true)
        h.published.clear()

        // Capture send-time ALLOW policy, then simulate user toggling off / Nearby-only
        // on the UI thread (updating atomic liveOutboundPolicy) before the serial dispatcher
        // processes setEnabled(false) / setNearbyOnly(true).
        val policyAtSend = h.engine.currentOutboundPolicy()
        assertEquals(BridgeOutboundPolicy.ALLOWED, policyAtSend)
        h.livePolicyOverride = BridgeOutboundPolicy.DENIED

        val published = h.engine.bridgeOutgoing(
            content = "must not leave radio after toggle",
            senderPeerId = "0102030405060708",
            timestampMs = h.nowMs,
            nickname = "alice",
            policyAtSend = policyAtSend
        )
        assertFalse(published)
        assertTrue(h.published.isEmpty())
        assertTrue(h.directedSends.isEmpty())

        // Same invariant holds for offline TO_BRIDGE mesh carrier handoff.
        h.relaysConnected = false
        val sentToBridge = h.engine.bridgeOutgoing(
            content = "must not hand off to bridge peer",
            senderPeerId = "0102030405060708",
            timestampMs = h.nowMs + 10L,
            nickname = "alice",
            policyAtSend = policyAtSend
        )
        assertFalse(sentToBridge)
        assertTrue(h.directedSends.isEmpty())

        // Live-location revocation also blocks TO_BRIDGE carrier handoff for a live-derived cell.
        h.livePolicyOverride = BridgeOutboundPolicy.ALLOWED
        h.liveConsentActive = false
        val blockedByLocation = h.engine.bridgeOutgoing(
            content = "must not hand off after location revocation",
            senderPeerId = "0102030405060708",
            timestampMs = h.nowMs + 20L,
            nickname = "alice",
            policyAtSend = policyAtSend
        )
        assertFalse(blockedByLocation)
        assertTrue(h.directedSends.isEmpty())
    }

    @Test
    fun passiveParticipantsExpireEvenWhenBridgingIsDisabled() {
        val h = Harness(relaysConnected = false)
        assertFalse(h.engine.isEnabled)

        val remote = h.remoteMeshEvent(content = "hello passively", nickname = "bob")
        val carrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", remote)
        )
        assertTrue(h.engine.handleMeshCarrier(carrier, "peer-bridge", directedToUs = false))
        assertEquals(1, h.latestState.participants.size)
        assertEquals(1, h.scheduledTimers.size)
        assertEquals(BridgeEngine.PARTICIPANT_FRESHNESS_MS, h.scheduledTimers.first().first)

        // Advance past PARTICIPANT_FRESHNESS_MS with bridging still disabled and fire expiry timer.
        h.nowMs += BridgeEngine.PARTICIPANT_FRESHNESS_MS + 1_000L
        h.fireTimers()
        assertTrue(h.latestState.participants.isEmpty())
        assertTrue(h.scheduledTimers.isEmpty())
    }

    @Test
    fun queuedBridgeUplinksAreRetainedWhenCellRelayPublicationFails() {
        val h = Harness(relaysConnected = false, publishSucceeds = false)
        h.engine.setEnabled(true)

        val deposit = h.remoteMeshEvent(content = "queued bridge uplink")
        val carrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_BRIDGE, "u4pruy", deposit)
        )
        assertTrue(h.engine.handleMeshCarrier(carrier, "peer-mesh", directedToUs = true))
        assertEquals(1, h.engine.queuedUplinkCount)

        // Forged TO_BRIDGE returns false and does not enqueue.
        h.signatureValid = { false }
        val forgedDeposit = h.remoteMeshEvent(content = "forged bridge uplink")
        val forgedCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_BRIDGE, "u4pruy", forgedDeposit)
        )
        assertFalse(h.engine.handleMeshCarrier(forgedCarrier, "peer-mesh", directedToUs = true))
        assertEquals(1, h.engine.queuedUplinkCount)
        h.signatureValid = { true }

        // Relays connect while geo-relay directory is unavailable -> publish returns false.
        h.relaysConnected = true
        h.engine.flushQueuedUplinks()
        assertTrue(h.published.isEmpty())
        assertEquals(1, h.engine.queuedUplinkCount)

        // Relay directory refreshes -> publish succeeds and drains the queue.
        h.publishSucceeds = true
        h.engine.onRelayDirectoryRefreshed()
        assertTrue(h.published.any { it.first.id == deposit.id })
        assertEquals(0, h.engine.queuedUplinkCount)
    }

    @Test
    fun passiveFromBridgeCarriersNeverTriggerColdIdentityDerivationForUntrustedCells() {
        val h = Harness(relaysConnected = false, ownLocation = "u4pruy" to 42L)
        assertFalse(h.engine.isEnabled)

        // 1. Forged FROM_BRIDGE packet while disabled never derives identity.
        h.signatureValid = { false }
        val forgedDisabled = h.remoteMeshEvent(content = "forged while disabled", cell = "u4pruy")
        val forgedDisabledCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", forgedDisabled)
        )
        assertFalse(h.engine.handleMeshCarrier(forgedDisabledCarrier, "gw-peer", directedToUs = false))
        assertTrue(h.derivedCells.isEmpty())

        // 2. Valid passive FROM_BRIDGE packet while disabled never derives identity.
        h.signatureValid = { true }
        val validPassive = h.remoteMeshEvent(content = "valid passive downlink", cell = "u4pruy")
        val validPassiveCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", validPassive)
        )
        assertTrue(h.engine.handleMeshCarrier(validPassiveCarrier, "gw-peer", directedToUs = false))
        assertEquals(1, h.timeline.size)
        assertTrue(h.derivedCells.isEmpty())

        // 3. While enabled, forged FROM_BRIDGE and forged rendezvous events never derive identity.
        h.relaysConnected = true
        h.engine.setEnabled(true)
        h.derivedCells.clear()

        h.signatureValid = { false }
        val forgedEnabled = h.remoteMeshEvent(content = "forged while enabled", cell = "u4pruy")
        val forgedEnabledCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", forgedEnabled)
        )
        assertFalse(h.engine.handleMeshCarrier(forgedEnabledCarrier, "gw-peer", directedToUs = false))
        h.engine.handleRendezvousEvent(forgedEnabled)
        assertTrue(h.derivedCells.isEmpty())

        // 4. While enabled, valid FROM_BRIDGE packets naming unrelated cells never derive identity.
        h.signatureValid = { true }
        val unrelatedCell = "ezs42e"
        assertFalse(unrelatedCell in h.engine.activeSubscribedCells)
        val unrelatedEvent = h.remoteMeshEvent(content = "unrelated cell carrier", cell = unrelatedCell)
        val unrelatedCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_BRIDGE, unrelatedCell, unrelatedEvent)
        )
        assertTrue(h.engine.handleMeshCarrier(unrelatedCarrier, "gw-peer", directedToUs = false))
        assertTrue(h.derivedCells.isEmpty())
    }

    @Test
    fun spamFilteredBridgedMessagesAreNotAdmittedOrRecordedAsParticipants() {
        val h = Harness(
            spamPredicate = { it.content.contains("spam-drop") }
        )
        h.engine.setEnabled(true)

        // Rendezvous path: spam-filtered message is neither injected, counted, nor recorded.
        val spamRendezvous = h.remoteMeshEvent(content = "spam-drop via rendezvous", nickname = "spammer1")
        h.engine.handleRendezvousEvent(spamRendezvous)
        assertTrue(h.timeline.isEmpty())
        assertTrue(h.latestState.participants.isEmpty())
        assertEquals(0L, h.engine.rendezvousInjected)

        // FROM_BRIDGE path: spam-filtered message is neither injected nor recorded.
        val spamDownlink = h.remoteMeshEvent(content = "spam-drop via carrier", nickname = "spammer2")
        val spamCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", spamDownlink)
        )
        assertTrue(h.engine.handleMeshCarrier(spamCarrier, "gw-peer", directedToUs = false))
        assertTrue(h.timeline.isEmpty())
        assertTrue(h.latestState.participants.isEmpty())
        assertEquals(0L, h.engine.rendezvousInjected)

        // Non-spam message on rendezvous path is still admitted, counted, and recorded.
        val legitRendezvous = h.remoteMeshEvent(content = "legit bridge message", nickname = "alice")
        h.engine.handleRendezvousEvent(legitRendezvous)
        assertEquals(1, h.timeline.size)
        assertEquals(1, h.latestState.participants.size)
        assertEquals(1L, h.engine.rendezvousInjected)
    }

    @Test
    fun blockedSendersAreSuppressedOnRendezvousAndCarrierPathsAndPrunedImmediately() {
        val h = Harness()
        h.engine.setEnabled(true)

        // Initially unblocked sender is admitted and tracked as a participant.
        val initial = h.remoteMeshEvent(content = "hello before block", nickname = "bob")
        h.engine.handleRendezvousEvent(initial)
        assertEquals(1, h.timeline.size)
        assertEquals(1, h.latestState.participants.size)
        assertEquals(1L, h.engine.rendezvousInjected)
        h.fireTimers()

        // Block the sender by pubkey and prune immediately (case-insensitive).
        h.blockedPubkeys += h.remoteIdentity.publicKeyHex
        h.engine.onSenderBlocked(h.remoteIdentity.publicKeyHex.uppercase())
        assertTrue(h.latestState.participants.isEmpty())

        // Subsequent rendezvous message is suppressed (not injected, not counted, not recorded, not downlinked).
        val blockedRendezvousMsg = h.remoteMeshEvent(content = "blocked rendezvous msg", nickname = "bob")
        h.engine.handleRendezvousEvent(blockedRendezvousMsg)
        assertEquals(1, h.timeline.size)
        assertTrue(h.latestState.participants.isEmpty())
        assertEquals(1L, h.engine.rendezvousInjected)
        assertEquals(0, h.engine.pendingDownlinkCount)

        // Subsequent rendezvous presence heartbeat is suppressed (not recorded as participant).
        val blockedPresence = NostrProtocol.createBridgePresenceEvent(
            cell = "u4pruy",
            senderIdentity = h.remoteIdentity,
            createdAtSeconds = (h.nowMs / 1000L).toInt()
        )
        h.engine.handleRendezvousEvent(blockedPresence)
        assertTrue(h.latestState.participants.isEmpty())

        // Subsequent FROM_BRIDGE carrier is suppressed while enabled...
        val blockedDownlink1 = h.remoteMeshEvent(content = "blocked carrier enabled", nickname = "bob")
        val carrier1 = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", blockedDownlink1)
        )
        assertTrue(h.engine.handleMeshCarrier(carrier1, "gw-peer", directedToUs = false))
        assertEquals(1, h.timeline.size)
        assertTrue(h.latestState.participants.isEmpty())
        assertEquals(0L, h.engine.downlinksReceived)

        // ...and also suppressed on the passive FROM_BRIDGE path while disabled.
        h.engine.setEnabled(false)
        val blockedDownlink2 = h.remoteMeshEvent(content = "blocked carrier disabled", nickname = "bob")
        val carrier2 = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", blockedDownlink2)
        )
        assertTrue(h.engine.handleMeshCarrier(carrier2, "gw-peer", directedToUs = false))
        assertEquals(1, h.timeline.size)
        assertTrue(h.latestState.participants.isEmpty())
        assertEquals(0L, h.engine.downlinksReceived)
    }

    @Test
    fun publishToCellRelaysDistinguishesLocalOutboundFromPresenceAndUplinkDeposits() {
        val h = Harness(relaysConnected = true)
        h.engine.setEnabled(true)

        // Enabling publishes a kind-20001 presence heartbeat with isLocalOutbound = false.
        assertEquals(listOf(false), h.publishedLocalOutboundFlags)

        // Local outgoing mesh message publishes with isLocalOutbound = true.
        val policy = h.engine.currentOutboundPolicy()
        assertTrue(
            h.engine.bridgeOutgoing("local outbound", "aabbccdd11223344", h.nowMs, "alice", policy)
        )
        assertEquals(listOf(false, true), h.publishedLocalOutboundFlags)

        // Peer TO_BRIDGE uplink deposit publishes with isLocalOutbound = false.
        val deposit = h.remoteMeshEvent(content = "peer deposit")
        val carrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_BRIDGE, "u4pruy", deposit)
        )
        assertTrue(h.engine.handleMeshCarrier(carrier, "peer-mesh", directedToUs = true))
        assertEquals(listOf(false, true, false), h.publishedLocalOutboundFlags)
    }

    @Test
    fun forgedDownlinkReusingPublishedEventIdIsRejectedBeforeRelay() {
        val h = Harness(
            relaysConnected = true,
            signatureValid = { it.isValidSignature() }
        )
        h.engine.setEnabled(true)

        val policy = h.engine.currentOutboundPolicy()
        assertTrue(
            h.engine.bridgeOutgoing("legit bridge msg", "aabbccdd11223344", h.nowMs, "alice", policy)
        )
        val published = h.published.last().first

        // Attacker reuses the published event ID with forged content and bogus signature.
        val forged = published.copy(content = "forged payload", sig = "00".repeat(64))
        val forgedCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", forged)
        )
        assertFalse(h.engine.handleMeshCarrier(forgedCarrier, "peer-attacker", directedToUs = false))

        // The genuine signed event itself is still accepted cleanly (and suppressed from re-injecting).
        val genuineCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", published)
        )
        assertTrue(h.engine.handleMeshCarrier(genuineCarrier, "peer-relay", directedToUs = false))
    }

    @Test
    fun forgedBridgeUplinksWithVictimSenderIdDoNotExhaustVictimRateBudget() {
        var sigValid = false
        val h = Harness(relaysConnected = true, signatureValid = { sigValid })
        h.engine.setEnabled(true)
        h.published.clear()

        // Attacker floods 20 forged TO_BRIDGE packets claiming victim's unsigned senderID.
        repeat(20) { i ->
            val forged = h.remoteMeshEvent(content = "forged-$i")
            val carrier = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_BRIDGE, "u4pruy", forged)
            )
            assertFalse(h.engine.handleMeshCarrier(carrier, "victim-peer", directedToUs = true))
        }
        assertTrue(h.published.isEmpty())

        // Legitimate victim still has their full 10/min uplink quota intact.
        sigValid = true
        repeat(10) { i ->
            val legit = h.remoteMeshEvent(content = "legit-$i")
            val carrier = requireNotNull(
                NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_BRIDGE, "u4pruy", legit)
            )
            assertTrue(h.engine.handleMeshCarrier(carrier, "victim-peer", directedToUs = true))
        }
        assertEquals(10, h.published.size)

        // Valid signed burst beyond 10/min is still rate-limited.
        val eleventh = h.remoteMeshEvent(content = "legit-10")
        val eleventhCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_BRIDGE, "u4pruy", eleventh)
        )
        assertFalse(h.engine.handleMeshCarrier(eleventhCarrier, "victim-peer", directedToUs = true))
        assertEquals(10, h.published.size)
    }

    @Test
    fun verifyDirectedCarrierForRelayVerifiesWithoutDepositingEvenWhenDisabled() {
        var sigValid = true
        val h = Harness(relaysConnected = true, signatureValid = { sigValid })
        assertFalse(h.engine.isEnabled)

        val validEvent = h.remoteMeshEvent(content = "relay-me-bridge", cell = "u4pruy")
        val toBridge = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_BRIDGE, "u4pruy", validEvent)
        )
        assertTrue(h.engine.verifyDirectedCarrierForRelay(toBridge))
        assertTrue(h.published.isEmpty())
        assertTrue(h.broadcasts.isEmpty())
        assertTrue(h.timeline.isEmpty())
        assertEquals(0L, h.engine.uplinksAccepted)
        assertEquals(0, h.engine.queuedUplinkCount)

        // Invalid signature on a fresh event fails closed without poisoning dedup state.
        val badSigEvent = h.remoteMeshEvent(content = "relay-me-bridge-bad-sig", cell = "u4pruy")
        val badSigCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_BRIDGE, "u4pruy", badSigEvent)
        )
        sigValid = false
        assertFalse(h.engine.verifyDirectedCarrierForRelay(badSigCarrier))
        sigValid = true
        assertTrue(h.engine.verifyDirectedCarrierForRelay(badSigCarrier))

        // Broadcast direction (FROM_BRIDGE) fails closed.
        val fromBridge = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", validEvent)
        )
        assertFalse(h.engine.verifyDirectedCarrierForRelay(fromBridge))

        // Mismatched #r tag fails closed.
        val wrongCell = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_BRIDGE, "ezs42e", validEvent)
        )
        assertFalse(h.engine.verifyDirectedCarrierForRelay(wrongCell))

        // Non-precision-6 cell fails closed.
        val shortCell = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_BRIDGE, "u4pru", validEvent)
        )
        assertFalse(h.engine.verifyDirectedCarrierForRelay(shortCell))
    }

    @Test
    fun staleDownlinkDrainTimerFromBeforeDisableIsIgnoredAndReenableSchedulesFreshTimer() {
        val h = Harness(relaysConnected = true)
        h.engine.setEnabled(true)

        // First session queues a downlink and schedules jitter timer gen=1.
        h.engine.handleRendezvousEvent(h.remoteMeshEvent(content = "session-1-msg"))
        assertEquals(1, h.engine.pendingDownlinkCount)
        val staleDownlinkTimer = h.scheduledTimers.last { it.first == 500L }.second

        // Disable resets downlinkDrainScheduled and increments downlinkDrainGeneration.
        h.engine.setEnabled(false)
        assertEquals(0, h.engine.pendingDownlinkCount)

        // Re-enable and queue a new downlink: a fresh timer MUST be scheduled.
        h.engine.setEnabled(true)
        val timersBefore = h.scheduledTimers.size
        h.engine.handleRendezvousEvent(h.remoteMeshEvent(content = "session-2-msg"))
        assertEquals(1, h.engine.pendingDownlinkCount)
        assertTrue(
            "Re-enabled engine must schedule a fresh downlink drain timer",
            h.scheduledTimers.size > timersBefore
        )
        val freshDownlinkTimer = h.scheduledTimers.last { it.first == 500L }.second

        // Firing the stale timer from session 1 must NOT drain session 2's pending downlink.
        staleDownlinkTimer()
        assertTrue(h.broadcasts.isEmpty())
        assertEquals(1, h.engine.pendingDownlinkCount)

        // Firing the fresh timer drains session 2's downlink once.
        freshDownlinkTimer()
        assertEquals(1, h.broadcasts.size)
        assertEquals(0, h.engine.pendingDownlinkCount)
    }

    @Test
    fun liveLocationRevocationClearsPendingDownlinksAndSuppressesJitteredBroadcasts() {
        val h = Harness(ownLocation = "u4pruy" to 42L, meshAdvertisedCell = null)
        h.engine.setEnabled(true)

        // Queue a jittered downlink while subscribed to the live GPS cell.
        h.engine.handleRendezvousEvent(h.remoteMeshEvent(content = "live-cell-msg"))
        assertEquals(1, h.engine.pendingDownlinkCount)
        val pendingTimer = h.scheduledTimers.last { it.first == 500L }.second

        // Revoke live location (even if a peer advertises the exact same cell, old live downlinks
        // must be cleared and never broadcast).
        h.ownLocation = null
        h.meshAdvertisedCell = "u4pruy"
        h.engine.onLiveLocationRevoked()
        assertEquals(0, h.engine.pendingDownlinkCount)

        // Firing the captured jitter timer must emit ZERO FROM_BRIDGE broadcasts.
        pendingTimer()
        assertTrue(h.broadcasts.isEmpty())
    }

    @Test
    fun liveConsentRevocationAtDownlinkSendBoundaryPreventsFromBridgeBroadcast() {
        val h = Harness(ownLocation = "u4pruy" to 42L, liveConsentActive = true)
        h.engine.setEnabled(true)

        h.engine.handleRendezvousEvent(h.remoteMeshEvent(content = "racing-revocation-msg"))
        assertEquals(1, h.engine.pendingDownlinkCount)

        // Simulate live location consent revoked before onLiveLocationRevoked() runs on the
        // serial dispatcher, while the jitter timer fires first.
        h.liveConsentActive = false
        h.fireTimers()

        assertTrue(h.broadcasts.isEmpty())
        assertEquals(0L, h.engine.downlinksSent)
    }

    @Test
    fun closeRendezvousInvokesDependencyUnconditionallyEvenWhenSubscribedCellsEmpty() {
        val h = Harness(ownLocation = "u4pruy" to 42L, subscriptionOpens = false)
        h.engine.setEnabled(true)
        assertEquals("u4pruy", h.engine.activeCell)
        assertTrue(h.engine.activeSubscribedCells.isEmpty())

        val closesBefore = h.closedSubs
        h.engine.setEnabled(false)
        assertTrue(
            "Disabling must call closeRendezvousSubscription even when subscribedCells was empty",
            h.closedSubs > closesBefore
        )
    }

    @Test
    fun verifyDirectedCarrierForRelayDeduplicatesReplaysAndRejectsSeenMeshOrPublishedEvents() {
        var sigValid = true
        val h = Harness(relaysConnected = true, signatureValid = { sigValid })
        h.engine.setEnabled(true)

        // 1. Forged event fails signature and does NOT poison relayedDirectedEventIds.
        val replayEvent = h.remoteMeshEvent(content = "directed-bridge-replay", cell = "u4pruy")
        val replayCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_BRIDGE, "u4pruy", replayEvent)
        )
        sigValid = false
        assertFalse(h.engine.verifyDirectedCarrierForRelay(replayCarrier))

        // 2. Genuine event relays ONCE; subsequent replay (e.g. mutated outer timestamp/senderID)
        // is rejected to prevent mesh replay amplification.
        sigValid = true
        assertTrue(h.engine.verifyDirectedCarrierForRelay(replayCarrier))
        assertFalse(h.engine.verifyDirectedCarrierForRelay(replayCarrier))

        // 3. Event already received via FROM_BRIDGE (meshBroadcastEventIds) is rejected.
        val broadcastEvent = h.remoteMeshEvent(content = "already-broadcast", cell = "u4pruy")
        val fromBridge = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.FROM_BRIDGE, "u4pruy", broadcastEvent)
        )
        assertTrue(h.engine.handleMeshCarrier(fromBridge, "gw-peer", directedToUs = false))
        val toBridgeDupOfBroadcast = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_BRIDGE, "u4pruy", broadcastEvent)
        )
        assertFalse(h.engine.verifyDirectedCarrierForRelay(toBridgeDupOfBroadcast))

        // 4. Event already published locally (publishedEventIds) is rejected.
        val depositEvent = h.remoteMeshEvent(content = "already-published", cell = "u4pruy")
        val depositCarrier = requireNotNull(
            NostrCarrierPacket.fromNostrEvent(NostrCarrierPacket.Direction.TO_BRIDGE, "u4pruy", depositEvent)
        )
        assertTrue(h.engine.handleMeshCarrier(depositCarrier, "mesh-peer", directedToUs = true))
        assertFalse(h.engine.verifyDirectedCarrierForRelay(depositCarrier))

        // 5. wipe() resets relayedDirectedEventIds.
        h.engine.wipe()
        assertTrue(h.engine.verifyDirectedCarrierForRelay(replayCarrier))
    }
}
