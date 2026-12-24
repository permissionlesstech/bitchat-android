package com.bitchat.android.noise

import com.bitchat.android.noise.southernstorm.protocol.Noise
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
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
    private var nowMs = 1_000_000L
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
    fun `reconnect handshake keeps the session working until it completes`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)
        val established = aliceManager.getSession(bob.peerID)

        val message1 = aliceManager.initiateReconnectHandshake(bob.peerID)!!

        // Nothing waits for the replacement: the established session still works both ways.
        assertSame(established, aliceManager.getSession(bob.peerID))
        assertTrue(aliceManager.hasEstablishedSession(bob.peerID))
        assertEncrypts(aliceManager, alice.peerID, bobManager, bob.peerID)
        assertEncrypts(bobManager, bob.peerID, aliceManager, alice.peerID)

        val message2 = bobManager.processHandshakeMessage(alice.peerID, message1)!!
        val message3 = aliceManager.processHandshakeMessage(bob.peerID, message2)!!
        assertNull(bobManager.processHandshakeMessage(alice.peerID, message3))

        assertNotSame(established, aliceManager.getSession(bob.peerID))
        assertEncrypts(aliceManager, alice.peerID, bobManager, bob.peerID)
        assertEncrypts(bobManager, bob.peerID, aliceManager, alice.peerID)
    }

    @Test
    fun `reconnect handshake completes with a restarted peer`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)

        // Bob restarts and loses his session; alice still holds the old one.
        val restartedBob = manager(bob)
        val message1 = aliceManager.initiateReconnectHandshake(bob.peerID)!!
        val message2 = restartedBob.processHandshakeMessage(alice.peerID, message1)!!
        val message3 = aliceManager.processHandshakeMessage(bob.peerID, message2)!!
        assertNull(restartedBob.processHandshakeMessage(alice.peerID, message3))

        assertEncrypts(aliceManager, alice.peerID, restartedBob, bob.peerID)
        assertEncrypts(restartedBob, bob.peerID, aliceManager, alice.peerID)
    }

    @Test
    fun `packets in flight under the replaced keys still decrypt on both sides`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)

        val message1 = aliceManager.initiateReconnectHandshake(bob.peerID)!!
        val fromAliceBeforeSwitch = aliceManager.encrypt("a1".toByteArray(), bob.peerID)
        val fromBobBeforeHandshake = bobManager.encrypt("b1".toByteArray(), alice.peerID)
        val message2 = bobManager.processHandshakeMessage(alice.peerID, message1)!!
        val message3 = aliceManager.processHandshakeMessage(bob.peerID, message2)!!
        // Alice has switched; Bob has not seen message 3 yet and still sends under the old keys.
        val fromBobBeforeSwitch = bobManager.encrypt("b2".toByteArray(), alice.peerID)
        assertNull(bobManager.processHandshakeMessage(alice.peerID, message3))

        assertArrayEquals("a1".toByteArray(), bobManager.decrypt(fromAliceBeforeSwitch, alice.peerID))
        assertArrayEquals("b1".toByteArray(), aliceManager.decrypt(fromBobBeforeHandshake, bob.peerID))
        assertArrayEquals("b2".toByteArray(), aliceManager.decrypt(fromBobBeforeSwitch, bob.peerID))
        assertEncrypts(aliceManager, alice.peerID, bobManager, bob.peerID)
        assertEncrypts(bobManager, bob.peerID, aliceManager, alice.peerID)
    }

    @Test
    fun `a packet from the replaced session carries the replaced generation`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)
        val oldGeneration = aliceManager.getAuthenticatedSession(bob.peerID)

        val message1 = aliceManager.initiateReconnectHandshake(bob.peerID)!!
        val fromBobBeforeSwitch = bobManager.encrypt("old".toByteArray(), alice.peerID)
        val message2 = bobManager.processHandshakeMessage(alice.peerID, message1)!!
        assertNotNull(aliceManager.processHandshakeMessage(bob.peerID, message2))

        val result = aliceManager.decryptWithSession(fromBobBeforeSwitch, bob.peerID)
        assertEquals(oldGeneration, result.authenticatedSession)
        assertNotEquals(aliceManager.getAuthenticatedSession(bob.peerID), result.authenticatedSession)
    }

    @Test
    fun `the replaced session expires`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)
        val (first, second) = replaceKeepingTwoOldPackets(aliceManager, bobManager)
        assertArrayEquals("old 1".toByteArray(), aliceManager.decrypt(first, bob.peerID))

        nowMs += NoiseSessionManager.PREVIOUS_SESSION_LIFETIME_MS
        aliceManager.cleanupStaleHandshakes()

        assertFailsToDecrypt(aliceManager, second, bob.peerID)
        assertEncrypts(bobManager, bob.peerID, aliceManager, alice.peerID)
    }

    @Test
    fun `the replaced session decrypts until its lifetime ends, without waiting for a sweep`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)
        val (first, second) = replaceKeepingTwoOldPackets(aliceManager, bobManager)

        nowMs += NoiseSessionManager.PREVIOUS_SESSION_LIFETIME_MS - 1
        assertArrayEquals("old 1".toByteArray(), aliceManager.decrypt(first, bob.peerID))

        nowMs += 1
        assertFailsToDecrypt(aliceManager, second, bob.peerID)
        assertEncrypts(bobManager, bob.peerID, aliceManager, alice.peerID)
    }

    @Test
    fun `the replaced session refuses replays and failed attempts leave both replay windows intact`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)
        val (first, second) = replaceKeepingTwoOldPackets(aliceManager, bobManager)
        // Carries the same nonce as `first`, under the new keys.
        val current = bobManager.encrypt("new".toByteArray(), alice.peerID)
        val forgedSecond = second.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }

        // `first` fails on the live session before the replaced one decrypts it.
        assertArrayEquals("old 1".toByteArray(), aliceManager.decrypt(first, bob.peerID))
        assertFailsToDecrypt(aliceManager, first, bob.peerID)
        assertFailsToDecrypt(aliceManager, forgedSecond, bob.peerID)

        assertArrayEquals("old 2".toByteArray(), aliceManager.decrypt(second, bob.peerID))
        assertArrayEquals("new".toByteArray(), aliceManager.decrypt(current, bob.peerID))
    }

    @Test
    fun `a second replacement drops the first replaced session`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)
        val (fromFirstGeneration, _) = replaceKeepingTwoOldPackets(aliceManager, bobManager)
        val (fromSecondGeneration, _) = replaceKeepingTwoOldPackets(aliceManager, bobManager)

        assertFailsToDecrypt(aliceManager, fromFirstGeneration, bob.peerID)
        assertArrayEquals("old 1".toByteArray(), aliceManager.decrypt(fromSecondGeneration, bob.peerID))
    }

    @Test
    fun `removing the session also removes the replaced one`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)
        val (oldPacket, _) = replaceKeepingTwoOldPackets(aliceManager, bobManager)

        aliceManager.removeSession(bob.peerID)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)

        assertFailsToDecrypt(aliceManager, oldPacket, bob.peerID)
        assertEncrypts(bobManager, bob.peerID, aliceManager, alice.peerID)
    }

    @Test
    fun `a stalled reconnect handshake leaves the established session in place`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        val requests = recordRecoveries(aliceManager)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)
        val established = aliceManager.getSession(bob.peerID)

        assertNotNull(aliceManager.initiateReconnectHandshake(bob.peerID))
        expire(aliceManager)

        assertSame(established, aliceManager.getSession(bob.peerID))
        assertTrue(requests.isEmpty())
        assertEncrypts(aliceManager, alice.peerID, bobManager, bob.peerID)
        // A later revalidation can start again.
        assertNotNull(aliceManager.initiateReconnectHandshake(bob.peerID))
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

        assertNull(aliceManager.initiateReconnectHandshake(bob.peerID))
        assertSame(established, aliceManager.getSession(bob.peerID))
        assertTrue(aliceManager.hasEstablishedSession(bob.peerID))
    }

    @Test
    fun `reconnect handshake evicts a stale replacement candidate`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)
        val established = aliceManager.getSession(bob.peerID)

        // An unanswered responder candidate becomes stale before the next periodic sweep runs.
        val abandonedMessage1 = manager(bob).initiateHandshake(alice.peerID)!!
        assertNotNull(aliceManager.processHandshakeMessage(bob.peerID, abandonedMessage1))

        nowMs += 11_000
        val message1 = aliceManager.initiateReconnectHandshake(bob.peerID)
        assertNotNull(message1)
        assertSame(established, aliceManager.getSession(bob.peerID))

        // The new candidate, not the abandoned one, completes with bob.
        val message2 = bobManager.processHandshakeMessage(alice.peerID, message1!!)!!
        val message3 = aliceManager.processHandshakeMessage(bob.peerID, message2)!!
        assertNull(bobManager.processHandshakeMessage(alice.peerID, message3))
        assertEncrypts(aliceManager, alice.peerID, bobManager, bob.peerID)
    }

    @Test
    fun `a timed-out replacement attempt yields to the peer's message 1 before the sweep removes it`() {
        val (lower, higher) = byPeerID()
        val lowerManager = manager(lower)
        val higherManager = manager(higher)
        completeHandshake(lowerManager, lower.peerID, higherManager, higher.peerID)

        // The lower peer ID would win a collision, but its message 1 was lost and it timed out.
        assertNotNull(lowerManager.initiateReconnectHandshake(higher.peerID))
        nowMs += 11_000

        val message1 = higherManager.initiateReconnectHandshake(lower.peerID)!!
        val message2 = lowerManager.processHandshakeMessage(higher.peerID, message1)
        assertNotNull("A timed-out attempt must not refuse the peer's message 1", message2)
        val message3 = higherManager.processHandshakeMessage(lower.peerID, message2!!)!!
        assertNull(lowerManager.processHandshakeMessage(higher.peerID, message3))
        assertEncrypts(lowerManager, lower.peerID, higherManager, higher.peerID)
        assertEncrypts(higherManager, higher.peerID, lowerManager, lower.peerID)
    }

    @Test
    fun `a timed-out handshake yields to the peer's message 1 before the sweep removes it`() {
        val (lower, higher) = byPeerID()
        val lowerManager = manager(lower)
        val higherManager = manager(higher)

        assertNotNull(lowerManager.initiateHandshake(higher.peerID))
        nowMs += 11_000

        val message1 = higherManager.initiateHandshake(lower.peerID)!!
        val message2 = lowerManager.processHandshakeMessage(higher.peerID, message1)
        assertNotNull("A timed-out handshake must not refuse the peer's message 1", message2)
        val message3 = higherManager.processHandshakeMessage(lower.peerID, message2!!)!!
        assertNull(lowerManager.processHandshakeMessage(higher.peerID, message3))
        assertEncrypts(lowerManager, lower.peerID, higherManager, higher.peerID)
    }

    @Test
    fun `an unsent reconnect attempt is withdrawn so the next one starts at once`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)
        val established = aliceManager.getSession(bob.peerID)

        val unsent = aliceManager.initiateReconnectHandshake(bob.peerID)!!
        assertNull(aliceManager.initiateReconnectHandshake(bob.peerID))
        assertTrue(aliceManager.abandonReconnectHandshake(bob.peerID, unsent))
        assertSame(established, aliceManager.getSession(bob.peerID))

        val message1 = aliceManager.initiateReconnectHandshake(bob.peerID)!!
        // The withdrawn attempt's message 1 never withdraws a newer attempt.
        assertFalse(aliceManager.abandonReconnectHandshake(bob.peerID, unsent))
        val message2 = bobManager.processHandshakeMessage(alice.peerID, message1)!!
        val message3 = aliceManager.processHandshakeMessage(bob.peerID, message2)!!
        assertNull(bobManager.processHandshakeMessage(alice.peerID, message3))
        assertEncrypts(aliceManager, alice.peerID, bobManager, bob.peerID)
    }

    @Test
    fun `reconnect handshake requires an established session`() {
        val aliceManager = manager(alice)
        try {
            aliceManager.initiateReconnectHandshake(bob.peerID)
            fail("Reconnect must fail without an established session")
        } catch (_: NoiseSessionError.SessionNotEstablished) {
        }
        assertNull(aliceManager.getSession(bob.peerID))
    }

    /**
     * Alice revalidates with Bob; returns two packets Bob encrypted under the replaced keys before
     * he learned of the new session.
     */
    private fun replaceKeepingTwoOldPackets(
        aliceManager: NoiseSessionManager,
        bobManager: NoiseSessionManager
    ): Pair<ByteArray, ByteArray> {
        val message1 = aliceManager.initiateReconnectHandshake(bob.peerID)!!
        val first = bobManager.encrypt("old 1".toByteArray(), alice.peerID)
        val second = bobManager.encrypt("old 2".toByteArray(), alice.peerID)
        val message2 = bobManager.processHandshakeMessage(alice.peerID, message1)!!
        val message3 = aliceManager.processHandshakeMessage(bob.peerID, message2)!!
        assertNull(bobManager.processHandshakeMessage(alice.peerID, message3))
        return first to second
    }

    private fun assertFailsToDecrypt(
        manager: NoiseSessionManager,
        ciphertext: ByteArray,
        senderPeerID: String
    ) {
        try {
            manager.decrypt(ciphertext, senderPeerID)
            fail("Expected decryption to fail")
        } catch (_: Exception) {
        }
    }

    private fun byPeerID(): Pair<TestIdentity, TestIdentity> =
        if (alice.peerID < bob.peerID) alice to bob else bob to alice

    @Test
    fun `onSessionEstablished is invoked outside NoiseSessionManager monitor`() {
        val aliceManager = manager(alice)
        val bobManager = manager(bob)
        val callbackRan = AtomicBoolean(false)
        val heldLockInCallback = AtomicBoolean(true)
        val otherThreadAcquiredLock = AtomicBoolean(false)

        aliceManager.onSessionEstablished = { peerID, _ ->
            callbackRan.set(true)
            heldLockInCallback.set(Thread.holdsLock(aliceManager))
            val latch = CountDownLatch(1)
            val probe = Thread {
                assertNotNull(aliceManager.getAuthenticatedSession(peerID))
                otherThreadAcquiredLock.set(true)
                latch.countDown()
            }
            probe.start()
            assertTrue(
                "Other thread must acquire NoiseSessionManager lock while onSessionEstablished runs",
                latch.await(2, TimeUnit.SECONDS)
            )
            probe.join(2_000L)
        }

        completeHandshake(aliceManager, alice.peerID, bobManager, bob.peerID)

        assertTrue(callbackRan.get())
        assertFalse("onSessionEstablished must not hold NoiseSessionManager lock", heldLockInCallback.get())
        assertTrue(otherThreadAcquiredLock.get())
    }

    @Test
    fun `onSessionFailed is invoked outside NoiseSessionManager monitor on handshake error and timeout`() {
        val aliceManager = manager(alice)
        val heldOnError = AtomicBoolean(true)
        val errorRan = AtomicBoolean(false)
        aliceManager.onSessionFailed = { _, _ ->
            errorRan.set(true)
            heldOnError.set(Thread.holdsLock(aliceManager))
        }

        try {
            aliceManager.processHandshakeMessage(bob.peerID, byteArrayOf(1, 2, 3))
            fail("Expected handshake failure for truncated message")
        } catch (_: Exception) {
        }
        assertTrue(errorRan.get())
        assertFalse("onSessionFailed must not hold NoiseSessionManager lock on error", heldOnError.get())

        val heldOnTimeout = AtomicBoolean(true)
        val timeoutRan = AtomicBoolean(false)
        aliceManager.onSessionFailed = { _, _ ->
            timeoutRan.set(true)
            heldOnTimeout.set(Thread.holdsLock(aliceManager))
        }
        assertNotNull(aliceManager.initiateHandshake(bob.peerID))
        expire(aliceManager)

        assertTrue(timeoutRan.get())
        assertFalse("onSessionFailed must not hold NoiseSessionManager lock on timeout", heldOnTimeout.get())
    }

    private fun recordRecoveries(manager: NoiseSessionManager): MutableList<NoiseHandshakeRecoveryRequest> {
        val requests = mutableListOf<NoiseHandshakeRecoveryRequest>()
        manager.onHandshakeRecoveryRequired = { synchronized(requests) { requests += it } }
        return requests
    }

    private fun expire(manager: NoiseSessionManager) {
        nowMs += 11_000
        manager.cleanupStaleHandshakes()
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
        localPeerID = identity.peerID,
        clock = { nowMs }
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
