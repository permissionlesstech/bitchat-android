package com.bitchat.android.mesh

import com.bitchat.android.mesh.peer.DirectLinkAnnouncementPolicy
import com.bitchat.android.noise.NoisePeerIdentity
import com.bitchat.android.noise.NoiseSessionError
import com.bitchat.android.noise.NoiseSessionManager
import com.bitchat.android.noise.southernstorm.protocol.Noise
import com.bitchat.android.util.toHexString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseDirectLinkCoordinatorTest {
    private val currentLinksByAddress = mutableMapOf<String, MutableSet<String>>()
    private val observedPeerByLink = mutableMapOf<Pair<String, String>, String>()
    private val establishedPeers = mutableSetOf<String>()
    private val activePeers = mutableSetOf(PEER)
    private var now = 1_000L
    private var reconnectHandler: (String) -> ByteArray? = { byteArrayOf(0x01) }
    private var sendResult = true

    private val sentHandshakes = mutableListOf<String>()
    private val freshHandshakes = mutableListOf<String>()
    private val loggedErrors = mutableListOf<String>()
    private val abandoned = mutableListOf<Pair<String, String>>()

    private fun isLinkCurrent(address: String, linkID: String): Boolean =
        currentLinksByAddress[address]?.contains(linkID) == true

    private fun getObservedPeer(address: String, linkID: String): String? =
        observedPeerByLink[address to linkID]

    private fun setOnlyLink(address: String, linkID: String) {
        currentLinksByAddress[address] = mutableSetOf(linkID)
    }

    private fun addLink(address: String, linkID: String) {
        currentLinksByAddress.getOrPut(address) { mutableSetOf() }.add(linkID)
    }

    private fun observe(address: String, linkID: String, peerID: String) {
        observedPeerByLink[address to linkID] = peerID
    }

    private val coordinator = NoiseDirectLinkCoordinator(
        linkAuth = NoiseLinkAuthState(minimumRetryIntervalMs = RETRY_INTERVAL_MS),
        isLinkCurrent = ::isLinkCurrent,
        getObservedPeer = ::getObservedPeer,
        hasEstablishedSession = establishedPeers::contains,
        canInitiateHandshake = activePeers::contains,
        initiateReconnectHandshake = { peerID -> reconnectHandler(peerID) },
        abandonReconnectHandshake = { peerID, message1 -> abandoned += peerID to message1.toHexString() },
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
        setOnlyLink(ADDR_A, LINK_1)
        // Delayed server ANNOUNCE has not arrived yet: observedPeerByLink is still null.
        establishedPeers += PEER
        coordinator.onKeyExchangeCompleted(PEER, ADDR_A, LINK_1)

        // Remote peer's ANNOUNCE finally arrives on the same link.
        observe(ADDR_A, LINK_1, PEER)
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))

        assertTrue("Freshly authenticated link must not be revalidated", sentHandshakes.isEmpty())
    }

    @Test
    fun `handshake arriving on a link observed for a different peer is not marked for the claimed peer`() {
        setOnlyLink(ADDR_A, LINK_1)
        observe(ADDR_A, LINK_1, OTHER_PEER)
        establishedPeers += PEER

        coordinator.onKeyExchangeCompleted(PEER, ADDR_A, LINK_1)

        // Peer's real link still revalidates because LINK_1 was not recorded for PEER.
        setOnlyLink(ADDR_B, LINK_2)
        observe(ADDR_B, LINK_2, PEER)
        coordinator.onDirectAnnounce(observation(PEER, ADDR_B, LINK_2))

        assertEquals(listOf(PEER), sentHandshakes)
    }

    @Test
    fun `handshake completing on a stale replaced link is ignored`() {
        setOnlyLink(ADDR_A, LINK_2)
        observe(ADDR_A, LINK_2, PEER)
        establishedPeers += PEER

        coordinator.onKeyExchangeCompleted(PEER, ADDR_A, LINK_1)
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_2))

        assertEquals(listOf(PEER), sentHandshakes)
    }

    @Test
    fun `simultaneous client and server links at the same address share authentication coverage without redundant revalidation`() {
        addLink(ADDR_A, LINK_1) // e.g. server link
        addLink(ADDR_A, LINK_2) // e.g. client link at the same MAC address
        observe(ADDR_A, LINK_1, PEER)
        observe(ADDR_A, LINK_2, PEER)
        establishedPeers += PEER

        coordinator.onKeyExchangeCompleted(PEER, ADDR_A, LINK_1)

        // ANNOUNCE arriving on the coexisting link at the same address is covered by LINK_1.
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_2))
        assertTrue("Coexisting link at same address must not trigger redundant revalidation", sentHandshakes.isEmpty())

        // Once LINK_1 disconnects, LINK_2 is no longer covered and revalidates once.
        currentLinksByAddress[ADDR_A]?.remove(LINK_1)
        coordinator.onLinkDisconnected(LINK_1)
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_2))
        assertEquals(listOf(PEER), sentHandshakes)
    }

    @Test
    fun `relayed handshake completion retires prior generation direct link proofs`() {
        setOnlyLink(ADDR_A, LINK_1)
        observe(ADDR_A, LINK_1, PEER)
        establishedPeers += PEER
        coordinator.onKeyExchangeCompleted(PEER, ADDR_A, LINK_1)

        // A later session established over a relay (no direct link) retires LINK_1's proof.
        coordinator.onKeyExchangeCompleted(PEER, relayAddress = null, linkID = null)

        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertEquals(listOf(PEER), sentHandshakes)
    }

    @Test
    fun `starting a revalidation keeps the link proofs of the session still in use`() {
        setOnlyLink(ADDR_A, LINK_1)
        observe(ADDR_A, LINK_1, PEER)
        setOnlyLink(ADDR_B, LINK_2)
        observe(ADDR_B, LINK_2, PEER)
        establishedPeers += PEER
        // Another handshake completes on LINK_2 while the revalidation on LINK_1 is starting.
        reconnectHandler = {
            coordinator.onKeyExchangeCompleted(PEER, ADDR_B, LINK_2)
            byteArrayOf(0x01)
        }

        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        coordinator.onDirectAnnounce(observation(PEER, ADDR_B, LINK_2))

        assertEquals("LINK_2's proof must survive the revalidation", listOf(PEER), sentHandshakes)
    }

    @Test
    fun `deferred reconnect, failed send, or exception releases the link cooldown reservation`() {
        setOnlyLink(ADDR_A, LINK_1)
        observe(ADDR_A, LINK_1, PEER)
        establishedPeers += PEER

        // 1. Deferred (replacement candidate already in flight) -> returns null.
        reconnectHandler = { null }
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertTrue(sentHandshakes.isEmpty())

        // 2. Unexpected exception during reconnect start.
        reconnectHandler = { throw IllegalStateException("boom") }
        now += 1
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertEquals(listOf(PEER), loggedErrors)
        assertTrue(sentHandshakes.isEmpty())

        // 3. Transport refuses broadcast: the unsent attempt is withdrawn.
        reconnectHandler = { byteArrayOf(0x02) }
        sendResult = false
        now += 1
        coordinator.onDirectAnnounce(observation(PEER, ADDR_A, LINK_1))
        assertTrue(sentHandshakes.isEmpty())
        assertEquals(listOf(PEER to "02"), abandoned)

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
    fun `a revalidation that could not be sent does not hold up the next one`() {
        val local = identity()
        val remote = identity()
        val localPeerID = NoisePeerIdentity.derivePeerID(local.second)!!
        val remotePeerID = NoisePeerIdentity.derivePeerID(remote.second)!!
        val manager = NoiseSessionManager(local.first, local.second, localPeerID, clock = { now })
        val remoteManager = NoiseSessionManager(remote.first, remote.second, remotePeerID, clock = { now })
        try {
            val message2 = remoteManager.processHandshakeMessage(
                localPeerID,
                manager.initiateHandshake(remotePeerID)!!
            )!!
            remoteManager.processHandshakeMessage(localPeerID, manager.processHandshakeMessage(remotePeerID, message2)!!)
            setOnlyLink(ADDR_A, LINK_1)
            observe(ADDR_A, LINK_1, remotePeerID)
            val sent = mutableListOf<ByteArray>()
            var transportUp = false
            val realCoordinator = NoiseDirectLinkCoordinator(
                linkAuth = NoiseLinkAuthState(minimumRetryIntervalMs = RETRY_INTERVAL_MS),
                isLinkCurrent = ::isLinkCurrent,
                getObservedPeer = ::getObservedPeer,
                hasEstablishedSession = manager::hasEstablishedSession,
                canInitiateHandshake = { true },
                initiateReconnectHandshake = manager::initiateReconnectHandshake,
                abandonReconnectHandshake = { peerID, message1 ->
                    manager.abandonReconnectHandshake(peerID, message1)
                },
                initiateFreshHandshake = {},
                sendHandshake = { _, message -> if (transportUp) sent += message; transportUp },
                nowMs = { now }
            )

            realCoordinator.onDirectAnnounce(observation(remotePeerID, ADDR_A, LINK_1))
            assertTrue(sent.isEmpty())

            transportUp = true
            now += 1
            realCoordinator.onDirectAnnounce(observation(remotePeerID, ADDR_A, LINK_1))
            assertEquals(1, sent.size)
            assertTrue(manager.hasEstablishedSession(remotePeerID))
        } finally {
            manager.shutdown()
            remoteManager.shutdown()
        }
    }

    private fun identity(): Pair<ByteArray, ByteArray> {
        val dh = Noise.createDH("25519")
        return try {
            dh.generateKeyPair()
            val privateKey = ByteArray(32).also { dh.getPrivateKey(it, 0) }
            val publicKey = ByteArray(32).also { dh.getPublicKey(it, 0) }
            privateKey to publicKey
        } finally {
            dh.destroy()
        }
    }

    @Test
    fun `SessionNotEstablished race falls back to fresh handshake only while peer and transport are active`() {
        setOnlyLink(ADDR_A, LINK_1)
        observe(ADDR_A, LINK_1, PEER)
        establishedPeers += PEER
        reconnectHandler = { throw NoiseSessionError.SessionNotEstablished }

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
        setOnlyLink(ADDR_A, LINK_1)
        observe(ADDR_A, LINK_1, PEER)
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
