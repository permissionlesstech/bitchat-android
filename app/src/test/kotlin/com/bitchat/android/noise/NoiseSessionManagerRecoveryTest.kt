package com.bitchat.android.noise

import com.bitchat.android.noise.southernstorm.protocol.Noise
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NoiseSessionManagerRecoveryTest {
    private data class TestIdentity(
        val privateKey: ByteArray,
        val publicKey: ByteArray,
        val peerID: String
    )

    private val managers = mutableListOf<NoiseSessionManager>()
    private val alice = identity()
    private val bob = identity()

    @After
    fun tearDown() {
        managers.forEach(NoiseSessionManager::shutdown)
    }

    @Test
    fun `timed out retry-owning handshake requests exactly one bounded retry`() {
        val aliceManager = manager(alice)
        val requests = recordRecoveries(aliceManager)

        assertNotNull(aliceManager.initiateHandshake(bob.peerID, retryOnTimeout = true))
        expire(aliceManager)

        assertEquals(1, requests.size)
        assertEquals(bob.peerID, requests.single().peerID)
        assertNotNull(aliceManager.prepareHandshakeRecovery(requests.single()))
        assertTrue(aliceManager.getSession(bob.peerID)!!.isHandshaking())

        // The request is consumed, and the retry it started never retries.
        assertNull(aliceManager.prepareHandshakeRecovery(requests.single()))
        expire(aliceManager)
        expire(aliceManager)

        assertEquals(1, requests.size)
        assertNull(aliceManager.getSession(bob.peerID))
    }

    @Test
    fun `handshake without retry does not request recovery on timeout`() {
        val aliceManager = manager(alice)
        val requests = recordRecoveries(aliceManager)

        assertNotNull(aliceManager.initiateHandshake(bob.peerID))
        expire(aliceManager)

        assertTrue(requests.isEmpty())
    }

    @Test
    fun `established session cancels a pending retry`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        val requests = recordRecoveries(aliceManager)
        aliceManager.initiateHandshake(bob.peerID, retryOnTimeout = true)
        expire(aliceManager)

        completeHandshake(bobManager, bob.peerID, aliceManager, alice.peerID)

        assertNull(aliceManager.prepareHandshakeRecovery(requests.single()))
        assertTrue(aliceManager.hasEstablishedSession(bob.peerID))
    }

    @Test
    fun `removed peer cancels a pending retry`() {
        val aliceManager = manager(alice)
        val requests = recordRecoveries(aliceManager)
        aliceManager.initiateHandshake(bob.peerID, retryOnTimeout = true)
        expire(aliceManager)

        aliceManager.removeSession(bob.peerID)

        assertNull(aliceManager.prepareHandshakeRecovery(requests.single()))
        assertNull(aliceManager.getSession(bob.peerID))
    }

    @Test
    fun `cancelled retry cannot start a handshake`() {
        val aliceManager = manager(alice)
        val requests = recordRecoveries(aliceManager)
        aliceManager.initiateHandshake(bob.peerID, retryOnTimeout = true)
        expire(aliceManager)

        aliceManager.cancelHandshakeRecovery(requests.single())

        assertNull(aliceManager.prepareHandshakeRecovery(requests.single()))
        assertNull(aliceManager.getSession(bob.peerID))
    }

    @Test
    fun `retry transfers to a handshake already in progress`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        val requests = recordRecoveries(aliceManager)
        aliceManager.initiateHandshake(bob.peerID, retryOnTimeout = true)
        expire(aliceManager)

        // The peer started its own handshake before the retry ran.
        val message1 = bobManager.initiateHandshake(alice.peerID)!!
        assertNotNull(aliceManager.processHandshakeMessage(bob.peerID, message1))

        assertNull(aliceManager.prepareHandshakeRecovery(requests.single()))
        assertFalse(aliceManager.getSession(bob.peerID)!!.isInitiatorRole())

        // The in-progress handshake now owns the retry and requests it when it stalls.
        expire(aliceManager)
        assertEquals(2, requests.size)
        assertNotNull(aliceManager.prepareHandshakeRecovery(requests.last()))
        expire(aliceManager)
        assertEquals(2, requests.size)
    }

    @Test
    fun `reconnect handshake retires cached keys and completes with a restarted peer`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)

        // Bob restarts and loses his session; alice still holds the old one.
        val restartedBob = manager(bob)
        val message1 = aliceManager.initiateReconnectHandshake(bob.peerID, retryOnTimeout = true)!!

        assertFalse(aliceManager.hasEstablishedSession(bob.peerID))
        assertTrue(aliceManager.getSession(bob.peerID)!!.isHandshaking())

        val message2 = restartedBob.processHandshakeMessage(alice.peerID, message1)!!
        val message3 = aliceManager.processHandshakeMessage(bob.peerID, message2)!!
        assertNull(restartedBob.processHandshakeMessage(alice.peerID, message3))

        assertEncrypts(aliceManager, alice.peerID, restartedBob, bob.peerID)
        assertEncrypts(restartedBob, bob.peerID, aliceManager, alice.peerID)
    }

    @Test
    fun `reconnect handshake completes with a peer that kept its session`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)

        val message1 = aliceManager.initiateReconnectHandshake(bob.peerID, retryOnTimeout = true)!!
        val message2 = bobManager.processHandshakeMessage(alice.peerID, message1)!!
        val message3 = aliceManager.processHandshakeMessage(bob.peerID, message2)!!
        assertNull(bobManager.processHandshakeMessage(alice.peerID, message3))

        assertEncrypts(aliceManager, alice.peerID, bobManager, bob.peerID)
        assertEncrypts(bobManager, bob.peerID, aliceManager, alice.peerID)
    }

    @Test
    fun `reconnect handshake defers to a replacement already in progress`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)
        val established = aliceManager.getSession(bob.peerID)

        // Bob already started revalidating; alice answers as a responder candidate.
        val message1 = manager(bob).initiateHandshake(alice.peerID)!!
        assertNotNull(aliceManager.processHandshakeMessage(bob.peerID, message1))

        assertNull(aliceManager.initiateReconnectHandshake(bob.peerID, retryOnTimeout = true))
        assertSame(established, aliceManager.getSession(bob.peerID))
        assertTrue(aliceManager.hasEstablishedSession(bob.peerID))
    }

    @Test
    fun `reconnect handshake evicts a stale replacement candidate`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)

        // An unanswered responder candidate becomes stale before the next periodic sweep runs.
        val abandonedMessage1 = manager(bob).initiateHandshake(alice.peerID)!!
        assertNotNull(aliceManager.processHandshakeMessage(bob.peerID, abandonedMessage1))

        val message1 = aliceManager.initiateReconnectHandshake(
            peerID = bob.peerID,
            retryOnTimeout = true,
            nowMs = System.currentTimeMillis() + 11_000
        )
        assertNotNull(message1)
        assertFalse(aliceManager.hasEstablishedSession(bob.peerID))
        assertTrue(aliceManager.getSession(bob.peerID)!!.isHandshaking())
    }

    @Test
    fun `reconnect handshake requires an established session`() {
        val aliceManager = manager(alice)
        try {
            aliceManager.initiateReconnectHandshake(bob.peerID, retryOnTimeout = true)
            fail("Reconnect must fail without an established session")
        } catch (_: NoiseSessionError.SessionNotEstablished) {
        }
        assertNull(aliceManager.getSession(bob.peerID))
    }

    private fun recordRecoveries(manager: NoiseSessionManager): MutableList<NoiseHandshakeRecoveryRequest> {
        val requests = mutableListOf<NoiseHandshakeRecoveryRequest>()
        manager.onHandshakeRecoveryRequired = { synchronized(requests) { requests += it } }
        return requests
    }

    private fun expire(manager: NoiseSessionManager) {
        manager.cleanupStaleHandshakes(System.currentTimeMillis() + 11_000)
    }

    private fun assertEncrypts(
        sender: NoiseSessionManager,
        senderPeerID: String,
        receiver: NoiseSessionManager,
        receiverPeerID: String
    ) {
        val plaintext = "revalidated".toByteArray()
        val ciphertext = sender.encrypt(plaintext, receiverPeerID)
        assertArrayEquals(plaintext, receiver.decrypt(ciphertext, senderPeerID))
    }

    private fun completeHandshake(
        initiator: NoiseSessionManager,
        initiatorPeerID: String,
        responder: NoiseSessionManager,
        responderPeerID: String
    ) {
        val message1 = initiator.initiateHandshake(responderPeerID)!!
        val message2 = responder.processHandshakeMessage(initiatorPeerID, message1)!!
        val message3 = initiator.processHandshakeMessage(responderPeerID, message2)!!
        assertNull(responder.processHandshakeMessage(initiatorPeerID, message3))
    }

    private fun manager(identity: TestIdentity): NoiseSessionManager = NoiseSessionManager(
        localStaticPrivateKey = identity.privateKey,
        localStaticPublicKey = identity.publicKey,
        localPeerID = identity.peerID
    ).also { managers += it }

    private fun identity(): TestIdentity {
        val dh = Noise.createDH("25519")
        return try {
            dh.generateKeyPair()
            val privateKey = ByteArray(32)
            val publicKey = ByteArray(32)
            dh.getPrivateKey(privateKey, 0)
            dh.getPublicKey(publicKey, 0)
            TestIdentity(privateKey, publicKey, NoisePeerIdentity.derivePeerID(publicKey)!!)
        } finally {
            dh.destroy()
        }
    }
}
