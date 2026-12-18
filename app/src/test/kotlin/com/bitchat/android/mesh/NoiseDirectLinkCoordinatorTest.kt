package com.bitchat.android.mesh

import com.bitchat.android.noise.NoiseSessionError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseDirectLinkCoordinatorTest {
    private val currentLinksByAddress = mutableMapOf<String, String>()
    private val observedPeerByAddress = mutableMapOf<String, String>()
    private val establishedPeers = mutableSetOf<String>()
    private val activePeers = mutableSetOf(PEER)
    private var now = 1_000L
    private var reconnectHandler: (String, Boolean) -> ByteArray? = { _, _ -> byteArrayOf(0x01) }
    private var sendResult = true

    private val sentHandshakes = mutableListOf<String>()
    private val freshHandshakes = mutableListOf<String>()
    private val loggedErrors = mutableListOf<String>()

    private val coordinator = NoiseDirectLinkCoordinator(
        linkAuth = NoiseLinkAuthState(minimumRetryIntervalMs = RETRY_INTERVAL_MS),
        getCurrentLinkID = currentLinksByAddress::get,
        getObservedPeer = observedPeerByAddress::get,
        hasEstablishedSession = establishedPeers::contains,
        canInitiateHandshake = activePeers::contains,
        initiateReconnectHandshake = { peerID, retry -> reconnectHandler(peerID, retry) },
        initiateFreshHandshake = { peerID -> freshHandshakes += peerID },
        sendHandshake = { peerID, _ ->
            if (sendResult) sentHandshakes += peerID
            sendResult
        },
        nowMs = { now },
        onRevalidateError = { peerID, _ -> loggedErrors += peerID }
    )

    @Test
    fun `handshake completing before delayed peer announce marks link and skips redundant revalidation`() {
        currentLinksByAddress[ADDR_A] = LINK_1
        // Delayed server ANNOUNCE has not arrived yet: observedPeerByAddress[ADDR_A] is still null.
        establishedPeers += PEER
        coordinator.onKeyExchangeCompleted(PEER, ADDR_A, LINK_1)

        // Remote peer's ANNOUNCE finally arrives on the same link.
        observedPeerByAddress[ADDR_A] = PEER
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))

        assertTrue("Freshly authenticated link must not be revalidated", sentHandshakes.isEmpty())
    }

    @Test
    fun `handshake arriving on a link observed for a different peer is not marked for the claimed peer`() {
        currentLinksByAddress[ADDR_A] = LINK_1
        observedPeerByAddress[ADDR_A] = OTHER_PEER
        establishedPeers += PEER

        coordinator.onKeyExchangeCompleted(PEER, ADDR_A, LINK_1)

        // Peer's real link still revalidates because LINK_1 was not recorded for PEER.
        currentLinksByAddress[ADDR_B] = LINK_2
        observedPeerByAddress[ADDR_B] = PEER
        coordinator.onDirectAnnounce(observation(PEER, ADDR_B, LINK_2))

        assertEquals(listOf(PEER), sentHandshakes)
    }

    @Test
    fun `handshake completing on a stale replaced link is ignored`() {
        currentLinksByAddress[ADDR_A] = LINK_2
        observedPeerByAddress[ADDR_A] = PEER
        establishedPeers += PEER

        coordinator.onKeyExchangeCompleted(PEER, ADDR_A, LINK_1)
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_2))

        assertEquals(listOf(PEER), sentHandshakes)
    }

    @Test
    fun `relayed handshake completion retires prior generation direct link proofs`() {
        currentLinksByAddress[ADDR_A] = LINK_1
        observedPeerByAddress[ADDR_A] = PEER
        establishedPeers += PEER
        coordinator.onKeyExchangeCompleted(PEER, ADDR_A, LINK_1)

        // A later session established over a relay (no direct link) retires LINK_1's proof.
        coordinator.onKeyExchangeCompleted(PEER, relayAddress = null, linkID = null)

        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertEquals(listOf(PEER), sentHandshakes)
    }

    @Test
    fun `deferred reconnect, failed send, or exception releases the link cooldown reservation`() {
        currentLinksByAddress[ADDR_A] = LINK_1
        observedPeerByAddress[ADDR_A] = PEER
        establishedPeers += PEER

        // 1. Deferred (replacement candidate already in flight) -> returns null.
        reconnectHandler = { _, _ -> null }
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertTrue(sentHandshakes.isEmpty())

        // 2. Unexpected exception during reconnect start.
        reconnectHandler = { _, _ -> throw IllegalStateException("boom") }
        now += 1
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertEquals(listOf(PEER), loggedErrors)
        assertTrue(sentHandshakes.isEmpty())

        // 3. Transport refuses broadcast.
        reconnectHandler = { _, _ -> byteArrayOf(0x02) }
        sendResult = false
        now += 1
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertTrue(sentHandshakes.isEmpty())

        // 4. Subsequent announce still succeeds immediately without waiting 60 seconds.
        sendResult = true
        now += 1
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertEquals(listOf(PEER), sentHandshakes)

        // 5. Once sent, further announces on the same link are rate-limited.
        now += 1
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertEquals(listOf(PEER), sentHandshakes)
    }

    @Test
    fun `SessionNotEstablished race falls back to fresh handshake only while peer and transport are active`() {
        currentLinksByAddress[ADDR_A] = LINK_1
        observedPeerByAddress[ADDR_A] = PEER
        establishedPeers += PEER
        reconnectHandler = { _, _ -> throw NoiseSessionError.SessionNotEstablished }

        // Inactive/departed peer or paused transport must not start a fresh handshake.
        activePeers.clear()
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertTrue(freshHandshakes.isEmpty())

        // Active peer and transport starts a fresh handshake (and reservation was released).
        activePeers += PEER
        now += 1
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertEquals(listOf(PEER), freshHandshakes)
    }

    @Test
    fun `disconnect, session removal, peer removal, and clearAll retire proofs appropriately`() {
        currentLinksByAddress[ADDR_A] = LINK_1
        observedPeerByAddress[ADDR_A] = PEER
        establishedPeers += PEER
        coordinator.onKeyExchangeCompleted(PEER, ADDR_A, LINK_1)

        // Disconnect retires link proof and permits revalidation on reconnect.
        coordinator.onLinkDisconnected(LINK_1)
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertEquals(1, sentHandshakes.size)

        // Session removal retires proofs without clearing the active cooldown on LINK_1.
        coordinator.onSessionRemoved(PEER)
        now += 1
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertEquals(1, sentHandshakes.size)

        // Peer removal clears both proofs and cooldowns for that peer.
        coordinator.onPeerRemoved(PEER)
        now += 1
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertEquals(2, sentHandshakes.size)

        // clearAll (e.g. BLE transport disabled) clears all state.
        coordinator.onKeyExchangeCompleted(PEER, ADDR_A, LINK_1)
        coordinator.clearAll()
        now += 1
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertEquals(3, sentHandshakes.size)
    }

    private fun observation(peerID: String, address: String, linkID: String) =
        DirectLinkAnnouncementPolicy.Observation(
            peerID = peerID,
            relayAddress = address,
            ingressLinkID = linkID
        )

    private companion object {
        const val RETRY_INTERVAL_MS = 60_000L
        const val PEER = "0011223344556677"
        const val OTHER_PEER = "8899aabbccddeeff"
        const val ADDR_A = "link-addr-a"
        const val ADDR_B = "link-addr-b"
        const val LINK_1 = "link-1"
        const val LINK_2 = "link-2"
    }
}
