package com.bitchat.android.mesh

import com.bitchat.android.model.AnnounceV2
import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.model.RotatingPresence
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.noise.AuthenticatedNoiseSession
import com.bitchat.android.noise.NoisePeerIdentity
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class AuthenticatedPeerStateCoordinatorTest {
    private class MemoryStore : AuthenticatedPeerStateStore {
        val states = mutableMapOf<String, AuthenticatedPeerState>()
        val pins = mutableSetOf<String>()

        override fun load(fingerprint: String): AuthenticatedPeerState? = states[fingerprint]
        override fun persist(
            fingerprint: String,
            state: AuthenticatedPeerState,
            onCommitted: () -> Unit
        ): Boolean {
            states[fingerprint] = state
            if (state.capabilities.contains(PeerCapabilities.PRIVATE_MEDIA)) pins += fingerprint
            onCommitted()
            return true
        }
        override fun isPrivateMediaPinned(fingerprint: String): Boolean = fingerprint in pins
    }

    private val remoteStatic = ByteArray(32) { 0x33 }
    private val peerID = NoisePeerIdentity.derivePeerID(remoteStatic)!!
    private val firstSession = AuthenticatedNoiseSession(
        remoteStatic,
        ByteArray(32) { 0x71 }
    )
    private val secondSession = AuthenticatedNoiseSession(
        remoteStatic,
        ByteArray(32) { 0x72 }
    )
    private val localState = AuthenticatedPeerState(PeerCapabilities.PRIVATE_MEDIA, ByteArray(32) { 0x44 })
    private val remoteState = AuthenticatedPeerState(PeerCapabilities.PRIVATE_MEDIA, ByteArray(32) { 0x55 })

    private inner class RotationFixture(
        private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    ) {
        var active = firstSession
        var owner: String? = peerID
        var epoch = 100u
        var verified = 0
        var resolutions = 0
        var acceptState = true
        var acceptHint = true
        var holdWrites = false
        val writes = mutableListOf<DirectStateWrite>()
        val store = MemoryStore()
        val offers = mutableListOf<AuthenticatedPeerState>()
        val applied = mutableListOf<AuthenticatedPeerState>()
        val sent = mutableListOf<Triple<String, String, BitchatPacket>>()
        private val tag = ByteArray(8) { 0x12 }
        private val alias = ByteArray(8) { 0x34 }

        fun binding(epoch: UInt = this.epoch): ByteArray =
            ByteBuffer.allocate(76).putInt(epoch.toInt()).put(alias).array()

        fun incoming(epoch: UInt = this.epoch) = BitchatPacket(
            type = MessageType.ANNOUNCE_V2.value,
            senderID = alias,
            timestamp = epoch.toULong() * 3_600_000uL,
            payload = AnnounceV2(epoch, tag + ByteArray(56), PeerCapabilities.PEER_ID_ROTATION).encode(),
            ttl = 1u
        )

        val coordinator = AuthenticatedPeerStateCoordinator(
            scope = scope,
            authenticatedSessionProvider = { active },
            withAuthenticatedSession = { _, expected, action -> expected == active && action() },
            store = store,
            rotationEnabled = true,
            localStateProvider = { direct -> if (direct) localState.copy(rotationBinding = binding()) else localState },
            applyAuthenticatedState = { _, _, state -> applied += state },
            sendState = { _, state, session, write ->
                if (!acceptState || session != active) false else {
                    offers.add(state)
                    if (write != null) {
                        if (holdWrites) writes += write else write.complete(true)
                    }
                    true
                }
            },
            onResolution = { resolutions++ },
            verifyPresence = { binding, static, signing ->
                assertArrayEquals(remoteStatic, static)
                assertArrayEquals(remoteState.signingPublicKey, signing)
                verified++
                if (binding.last() != 0.toByte()) null else RotatingPresence(
                    ByteBuffer.wrap(binding).int.toUInt(),
                    incoming().copy(senderID = ByteArray(8) { 0x56 }),
                    alias, tag
                )
            },
            currentLinkOwner = { _, _ -> owner },
            sendToLink = { address, link, packet -> acceptHint && sent.add(Triple(address, link, packet)) },
            nowMs = { epoch.toLong() * 3_600_000L }
        )

        fun authenticate(link: String? = "link") {
            coordinator.onSessionAuthenticated(peerID, remoteStatic, active.sessionToken, "address", link)
        }

        fun prove(binding: ByteArray? = binding()): Boolean =
            coordinator.receive(peerID, remoteState.copy(rotationBinding = binding), active, "address", "link")

        fun observe(packet: BitchatPacket = incoming()) =
            coordinator.observePresence("address", "link", packet)
    }

    @Test
    fun `a rejected initial offer can be retried even without a remote binding`() = runTest {
        with(RotationFixture(backgroundScope)) {
            acceptState = false
            authenticate()
            assertTrue(offers.isEmpty())
            acceptState = true
            coordinator.reofferRotationBindings()
            assertArrayEquals(binding(), offers.single().rotationBinding)
            assertTrue(prove())
            assertEquals(1, sent.size)
            coordinator.clearAll()
        }
    }

    @Test
    fun `a hint waits for GATT success and a busy link cannot consume the epoch`() = runTest {
        with(RotationFixture(backgroundScope)) {
            holdWrites = true
            authenticate()
            assertTrue(prove())
            assertTrue(sent.isEmpty())
            val first = writes.single()
            assertEquals("link", first.id)
            first.complete(false)
            coordinator.reofferRotationBindings()
            first.complete(true) // stale callback cannot release the replacement write
            assertTrue(sent.isEmpty())
            acceptHint = false
            writes.last().complete(true)
            assertTrue(sent.isEmpty())
            acceptHint = true
            repeat(3) { coordinator.reofferRotationBindings() }
            assertEquals(1, sent.size)
            epoch++
            assertTrue(prove())
            assertEquals(3, writes.size)
            assertEquals(1, sent.size)
            writes.last().complete(true)
            assertEquals(2, sent.size)
            assertTrue(sent.all { it.second == first.id })
            epoch++
            coordinator.reofferRotationBindings()
            active = secondSession
            writes.last().complete(true)
            assertEquals(2, sent.size)
            coordinator.clearAll()
        }
    }

    @Test
    fun `indirect and opposite link proofs never authorize a binding`() {
        with(RotationFixture()) {
            authenticate(link = null)
            assertTrue(prove())
            assertTrue(offers.isNotEmpty() && offers.all { it.rotationBinding == null })
            assertEquals(0, verified)
            assertTrue(sent.isEmpty())
            active = secondSession
            authenticate()
            val state = remoteState.copy(rotationBinding = binding())
            assertTrue(coordinator.receive(peerID, state, active, "address", "second"))
            assertTrue(coordinator.receive(peerID, state, active))
            assertEquals(0, verified)
            assertTrue(sent.isEmpty())
            assertTrue(prove())
            assertEquals("link", sent.single().second)
            assertFalse(coordinator.observePresence("address", "second", incoming()))
            assertTrue(observe())
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `initial and rollover bursts observe hints after the peer state on the same owner queue`() = runTest {
        val processor = PacketProcessor("1111111111111111", StandardTestDispatcher(testScheduler))
        val base = mock<PacketProcessorDelegate>()
        with(RotationFixture(backgroundScope)) {
            var validations = 0
            processor.delegate = object : PacketProcessorDelegate by base {
                override fun getBroadcastRecipient() = ByteArray(8) { -1 }
                override fun validatePacketSecurity(packet: BitchatPacket, peerID: String): Boolean {
                    validations++
                    return true
                }
                override suspend fun handleNoiseEncrypted(routed: RoutedPacket) = prove()
            }
            authenticate()
            try {
                repeat(2) {
                    val proof = incoming().copy(
                        type = MessageType.NOISE_ENCRYPTED.value, recipientID = ByteArray(8) { 0x11 }
                    )
                    processor.processPacket(RoutedPacket(proof, peerID, "address", ingressLinkID = "link"))
                    coordinator.enqueuePresence(processor, "address", "link", incoming())
                    runCurrent()
                    assertEquals(it + 1, validations)
                    assertEquals(it + 1, verified)
                    assertEquals(it + 1, sent.size)
                    assertFalse(observe()) // The queued hint already consumed this epoch.
                    epoch++
                }
            } finally {
                processor.shutdown()
                coordinator.clearAll()
            }
        }
    }

    @Test
    fun `rotating bindings stay out of identity pins and do not change proof equality`() {
        with(RotationFixture()) {
            authenticate()
            assertFalse(observe())
            assertTrue(prove(binding().also { it[75] = 1 }))
            assertTrue(sent.isEmpty())
            assertFalse(observe())
            assertTrue(prove())
            assertTrue(prove(null))
            assertTrue(prove())
            assertEquals(remoteState, store.states.values.single())
            assertEquals(remoteState, applied.single())
            assertEquals(AuthenticatedPeerStateStatus.Proven(remoteState), coordinator.status(peerID, active))
            assertEquals(2, offers.size)
            offers.forEach { assertArrayEquals(binding(), it.rotationBinding) }
            assertEquals(2, verified)
            assertEquals("address", sent.single().first)
            assertEquals("link", sent.single().second)
            assertEquals(MessageType.ANNOUNCE_V2.value, sent.single().third.type)
            val before = resolutions
            assertFalse(observe(incoming().copy(senderID = ByteArray(8))))
            assertTrue(observe())
            assertFalse(observe())
            assertEquals(before, resolutions)
        }
    }

    @Test
    fun `presence requires the live direct handshake link and its verified owner`() {
        with(RotationFixture()) {
            coordinator.status(peerID, active) // A policy read may precede the direct callback.
            authenticate()
            owner = null
            assertTrue(prove())
            assertTrue(sent.isEmpty())
            assertFalse(observe())
            owner = "other"
            coordinator.reofferRotationBindings()
            assertTrue(sent.isEmpty())
            assertFalse(observe())
            owner = peerID
            coordinator.reofferRotationBindings()
            assertTrue(sent.isEmpty())
            assertTrue(prove())
            assertEquals(1, sent.size)
            assertFalse(coordinator.observePresence("address", "replacement", incoming()))
            assertFalse(coordinator.observePresence("other", "link", incoming()))
            active = secondSession
            assertFalse(observe())
            authenticate(link = null)
            assertTrue(prove())
            assertFalse(observe())
            assertEquals(1, sent.size)
        }
    }

    @Test
    fun `early remote epoch does not suppress our next hint`() {
        with(RotationFixture()) {
            authenticate()
            assertTrue(prove())
            assertTrue(prove(binding(epoch + 1u)))
            assertEquals(1, sent.size)
            epoch++
            repeat(2) { coordinator.reofferRotationBindings() }
            assertEquals(2, sent.size)
            assertEquals(3, offers.size)
            assertTrue(observe())
            assertFalse(observe())
        }
    }

    @Test
    fun `rotation is monotonic per generation and never probes a legacy peer`() {
        with(RotationFixture()) {
            authenticate()
            assertTrue(prove(null))
            epoch++
            coordinator.reofferRotationBindings()
            assertEquals(2, offers.size)
            assertTrue(sent.isEmpty())
            assertTrue(prove())
            assertTrue(observe())
            repeat(3) { coordinator.reofferRotationBindings() }
            assertEquals(3, offers.size)
            assertArrayEquals(binding(), offers.last().rotationBinding)
            assertEquals(1, sent.size)
            epoch++
            repeat(2) { coordinator.reofferRotationBindings() }
            assertEquals(4, offers.size)
            assertTrue(prove())
            assertTrue(prove(binding(epoch - 1u)))
            assertEquals(3, verified)
            assertEquals(2, sent.size)
            assertFalse(observe(incoming(epoch - 1u)))
            assertTrue(observe())
            active = secondSession
            authenticate()
            assertFalse(observe())
            assertTrue(prove())
            assertTrue(observe())
            assertEquals(3, sent.size)
            coordinator.clearAll()
            assertFalse(observe())
            assertFalse(prove())
        }
    }

    @Test
    fun `every generation emits and first valid proof echoes exactly once`() {
        val store = MemoryStore()
        val sent = CopyOnWriteArrayList<AuthenticatedPeerState>()
        val applied = CopyOnWriteArrayList<AuthenticatedPeerState>()
        var activeSession = firstSession
        val coordinator = AuthenticatedPeerStateCoordinator(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            authenticatedSessionProvider = { activeSession },
            withAuthenticatedSession = { _, expected, action ->
                if (expected == activeSession) action() else false
            },
            store = store,
            localStateProvider = { localState },
            applyAuthenticatedState = { _, key, state ->
                assertArrayEquals(remoteStatic, key)
                applied += state
            },
            sendState = { _, state, _, _ -> sent.add(state) },
            onResolution = {},
            proofTimeoutMs = 5_000
        )

        coordinator.onSessionAuthenticated(peerID, remoteStatic, firstSession.sessionToken)
        assertEquals(AuthenticatedPeerStateStatus.Awaiting, coordinator.status(peerID, firstSession))
        assertEquals(1, sent.size)
        assertTrue(coordinator.receive(peerID, remoteState, firstSession))
        assertEquals(2, sent.size)
        assertTrue(coordinator.receive(peerID, remoteState, firstSession))
        assertEquals("Repeated proof must not echo again", 2, sent.size)
        assertEquals(1, applied.size)

        val different = AuthenticatedPeerState(PeerCapabilities.NONE, ByteArray(32) { 0x66 })
        assertFalse(
            "A generation cannot replace its first proof",
            coordinator.receive(peerID, different, firstSession)
        )

        activeSession = secondSession
        // Policy can observe the crypto swap before its completion callback. It must adopt the
        // new token as Awaiting instead of reusing gen-N Proven state.
        assertEquals(AuthenticatedPeerStateStatus.Awaiting, coordinator.status(peerID, secondSession))
        assertEquals(3, sent.size)
        coordinator.onSessionAuthenticated(peerID, remoteStatic, secondSession.sessionToken)
        assertEquals(3, sent.size)
        assertEquals(AuthenticatedPeerStateStatus.Awaiting, coordinator.status(peerID, secondSession))
        assertFalse(coordinator.receive(peerID, remoteState, firstSession))
        assertTrue(coordinator.receive(peerID, different, secondSession))
        assertEquals(4, sent.size)
        assertEquals(2, applied.size)
    }

    @Test
    fun `live generation is adopted once and watchdog is never reset by policy reads`() = runBlocking {
        val sent = CopyOnWriteArrayList<AuthenticatedPeerState>()
        val resolutions = CopyOnWriteArrayList<String>()
        val coordinator = AuthenticatedPeerStateCoordinator(
            scope = this,
            authenticatedSessionProvider = { firstSession },
            withAuthenticatedSession = { _, expected, action ->
                if (expected == firstSession) action() else false
            },
            store = MemoryStore(),
            localStateProvider = { localState },
            applyAuthenticatedState = { _, _, _ -> },
            sendState = { _, state, _, _ -> sent += state; true },
            onResolution = resolutions::add,
            proofTimeoutMs = 20
        )

        assertEquals(AuthenticatedPeerStateStatus.Awaiting, coordinator.status(peerID, firstSession))
        delay(10)
        assertEquals(AuthenticatedPeerStateStatus.Awaiting, coordinator.status(peerID, firstSession))
        delay(25)

        assertEquals(AuthenticatedPeerStateStatus.TimedOut, coordinator.status(peerID, firstSession))
        assertEquals(1, sent.size)
        assertEquals(listOf(peerID), resolutions)
    }

    @Test
    fun `delayed old completion cannot replace a newer tracked generation`() {
        val sentTokens = CopyOnWriteArrayList<ByteArray>()
        var activeSession = secondSession
        val coordinator = AuthenticatedPeerStateCoordinator(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            authenticatedSessionProvider = { activeSession },
            withAuthenticatedSession = { _, expected, action ->
                if (expected == activeSession) action() else false
            },
            store = MemoryStore(),
            localStateProvider = { localState },
            applyAuthenticatedState = { _, _, _ -> },
            sendState = { _, _, session, _ -> sentTokens += session.sessionToken; true },
            onResolution = {},
            proofTimeoutMs = 5_000
        )

        coordinator.onSessionAuthenticated(peerID, remoteStatic, secondSession.sessionToken)
        coordinator.onSessionAuthenticated(peerID, remoteStatic, firstSession.sessionToken)

        assertEquals(AuthenticatedPeerStateStatus.Awaiting, coordinator.status(peerID, secondSession))
        assertEquals(1, sentTokens.size)
        assertArrayEquals(secondSession.sessionToken, sentTokens.single())
    }

    @Test
    fun `watchdog resolves no-proof generation without trusting persisted prior state`() = runBlocking {
        val store = MemoryStore()
        store.states[fingerprint(remoteStatic)] = remoteState
        val resolutions = CopyOnWriteArrayList<String>()
        val coordinator = AuthenticatedPeerStateCoordinator(
            scope = this,
            authenticatedSessionProvider = { firstSession },
            withAuthenticatedSession = { _, expected, action ->
                if (expected == firstSession) action() else false
            },
            store = store,
            localStateProvider = { localState },
            applyAuthenticatedState = { _, _, _ -> },
            sendState = { _, _, _, _ -> true },
            onResolution = resolutions::add,
            proofTimeoutMs = 20
        )

        coordinator.onSessionAuthenticated(peerID, remoteStatic, firstSession.sessionToken)
        delay(50)

        assertEquals(AuthenticatedPeerStateStatus.TimedOut, coordinator.status(peerID, firstSession))
        assertEquals(listOf(peerID), resolutions)
    }

    @Test
    fun `copied-static preannounce Ed key is replaced by authenticated proof`() {
        val peerManager = PeerManager()
        val attackerEd = ByteArray(32) { 0x11 }
        val victimEd = ByteArray(32) { 0x22 }
        peerManager.updatePeerInfoFromVerifiedAnnouncement(
            peerID,
            "attacker-name",
            remoteStatic,
            attackerEd,
            true,
            PeerCapabilities.PRIVATE_MEDIA
        )
        val coordinator = AuthenticatedPeerStateCoordinator(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            authenticatedSessionProvider = { firstSession },
            withAuthenticatedSession = { _, expected, action ->
                if (expected == firstSession) action() else false
            },
            store = MemoryStore(),
            localStateProvider = { localState },
            applyAuthenticatedState = peerManager::applyAuthenticatedPeerState,
            sendState = { _, _, _, _ -> true },
            onResolution = {},
            proofTimeoutMs = 5_000
        )
        coordinator.onSessionAuthenticated(peerID, remoteStatic, firstSession.sessionToken)

        assertTrue(
            coordinator.receive(
                peerID,
                AuthenticatedPeerState(PeerCapabilities.PRIVATE_MEDIA, victimEd),
                firstSession
            )
        )
        val peer = peerManager.getPeerInfo(peerID)!!
        assertArrayEquals(victimEd, peer.signingPublicKey)
        assertEquals(peerID, peer.nickname)
        assertFalse("Copied self-signed nickname must lose verified status", peer.isVerifiedNickname)
        assertFalse(peer.hasVerifiedAnnouncement)
    }

    @Test
    fun `failed durable persistence cannot publish peer state in memory`() {
        val applied = CopyOnWriteArrayList<AuthenticatedPeerState>()
        val store = object : AuthenticatedPeerStateStore {
            override fun load(fingerprint: String): AuthenticatedPeerState? = null
            override fun persist(
                fingerprint: String,
                state: AuthenticatedPeerState,
                onCommitted: () -> Unit
            ): Boolean = false
            override fun isPrivateMediaPinned(fingerprint: String): Boolean = false
        }
        val coordinator = AuthenticatedPeerStateCoordinator(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            authenticatedSessionProvider = { firstSession },
            withAuthenticatedSession = { _, expected, action ->
                if (expected == firstSession) action() else false
            },
            store = store,
            localStateProvider = { localState },
            applyAuthenticatedState = { _, _, state -> applied += state },
            sendState = { _, _, _, _ -> true },
            onResolution = {},
            proofTimeoutMs = 5_000
        )
        coordinator.onSessionAuthenticated(peerID, remoteStatic, firstSession.sessionToken)

        assertFalse(coordinator.receive(peerID, remoteState, firstSession))
        assertEquals(AuthenticatedPeerStateStatus.Awaiting, coordinator.status(peerID, firstSession))
        assertTrue(applied.isEmpty())
    }

    @Test
    fun `stale decryption lease cannot persist or apply after generation replacement`() {
        var activeSession = firstSession
        var persistCalls = 0
        var applyCalls = 0
        val store = object : AuthenticatedPeerStateStore {
            override fun load(fingerprint: String): AuthenticatedPeerState? = null
            override fun persist(
                fingerprint: String,
                state: AuthenticatedPeerState,
                onCommitted: () -> Unit
            ): Boolean {
                persistCalls += 1
                onCommitted()
                return true
            }
            override fun isPrivateMediaPinned(fingerprint: String): Boolean = false
        }
        val coordinator = AuthenticatedPeerStateCoordinator(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            authenticatedSessionProvider = { activeSession },
            withAuthenticatedSession = { _, expected, action ->
                if (expected == activeSession) action() else false
            },
            store = store,
            localStateProvider = { localState },
            applyAuthenticatedState = { _, _, _ -> applyCalls += 1 },
            sendState = { _, _, _, _ -> true },
            onResolution = {},
            proofTimeoutMs = 5_000
        )
        coordinator.onSessionAuthenticated(peerID, remoteStatic, firstSession.sessionToken)
        activeSession = secondSession

        assertFalse(coordinator.receive(peerID, remoteState, firstSession))
        assertEquals(0, persistCalls)
        assertEquals(0, applyCalls)
    }

    private fun fingerprint(key: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(key).joinToString("") { "%02x".format(it) }
}
