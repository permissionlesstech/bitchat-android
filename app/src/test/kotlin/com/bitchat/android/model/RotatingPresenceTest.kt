package com.bitchat.android.model

import com.bitchat.android.protocol.BinaryProtocol
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.Assert.*
import org.junit.Test

class RotatingPresenceTest {
    private val now = 360_000_000L
    private val hour = 3_600_000L
    private val alice = ByteArray(32) { (it + 1).toByte() }
    private val bob = ByteArray(32) { (it + 41).toByte() }
    private val keyA = ByteArray(32) { (it + 73).toByte() }
    private val keyB = ByteArray(32) { (it + 116).toByte() }
    private fun offer(
        noiseKey: ByteArray, signingKey: ByteArray, at: Long, publicKey: ByteArray = noise(noiseKey)
    ): ByteArray =
        RotatingPresence.binding(noiseKey, publicKey, { message ->
            Ed25519Signer().run {
                init(true, Ed25519PrivateKeyParameters(signingKey, 0))
                update(message, 0, message.size)
                generateSignature()
            }
        }, at)!!

    private fun noise(seed: ByteArray) = X25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded
    private fun signing(seed: ByteArray) = Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded

    @Test
    fun appleDirectFrameMatchesAuthenticatedSession() {
        val proof = offer(alice, alice, now)
        val received = RotatingPresence.verify(proof, noise(alice), signing(alice), bob, noise(bob), now)!!
        val bytes = "012c010000000015752a0000004cf7c08c528506a37401040000006402407a9ee8c49eef3473000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f202122232425262728292a2b2c2d2e2f303132333435363703020040"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertTrue(received.matches(BinaryProtocol.decode(bytes)!!, now))
    }

    @Test
    fun signedOffersAndDirectAnnouncementsRoundTripOnBothSides() {
        val binding = offer(alice, keyA, now)
        val state = AuthenticatedPeerState(PeerCapabilities.LOCAL_SUPPORTED, signing(keyA), binding)
        val decoded = AuthenticatedPeerState.decode(state.encode())!!
        assertEquals(state, decoded)
        val b = RotatingPresence.verify(decoded.rotationBinding!!, noise(alice), decoded.signingPublicKey,
            bob, noise(bob), now)!!
        val a = RotatingPresence.verify(offer(bob, keyB, now),
            noise(bob), signing(keyB), alice, noise(alice), now)!!
        val frame = BinaryProtocol.decode(BinaryProtocol.encode(a.outgoing, padding = false)!!)!!
        assertTrue(b.matches(frame, now))
        assertTrue(a.matches(b.outgoing, now + hour))
        assertFalse(a.matches(b.outgoing, now + 2 * hour))
        assertFalse(a.matches(frame, now))
        assertFalse(b.matches(frame.copy(ttl = 2u), now))
        assertFalse(b.matches(frame.copy(recipientID = ByteArray(8)), now))
        assertFalse(b.matches(frame.copy(payload = frame.payload.clone().apply { fill(0, 8, 72) }), now))
        assertFalse(PeerCapabilities.LOCAL_SUPPORTED.contains(PeerCapabilities.PEER_ID_ROTATION))
    }

    @Test
    fun preEpochClocksClampBothFrameTimestampAndAliasToZero() {
        val proofA = offer(alice, keyA, 0)
        val proofB = offer(bob, keyB, 0)
        for (at in listOf(Long.MIN_VALUE, -1L, 0L)) {
            assertArrayEquals(proofA, offer(alice, keyA, at))
            val a = RotatingPresence.verify(proofB, noise(bob), signing(keyB), alice, noise(alice), at)!!
            val b = RotatingPresence.verify(proofA, noise(alice), signing(keyA), bob, noise(bob), at)!!
            assertEquals(0uL, a.outgoing.timestamp)
            assertTrue(b.matches(a.outgoing, at))
        }
    }

    @Test
    fun validSignatureCannotAuthorizeLowOrderNoiseKey() {
        val lowOrder = ByteArray(32)
        val signed = offer(alice, keyA, now, publicKey = lowOrder)
        assertNull(RotatingPresence.verify(signed, lowOrder, signing(keyA), bob, noise(bob), now))
    }

    @Test
    fun invalidBindingsCannotAuthorizePresence() {
        val proof = offer(alice, keyA, now)
        fun receive(bytes: ByteArray, at: Long = now) =
            RotatingPresence.verify(bytes, noise(alice), signing(keyA), bob, noise(bob), at)
        assertNull(RotatingPresence.binding(alice, noise(alice), { null }, now))
        assertNull(receive(offer(alice, alice, now)))
        assertNull(receive(proof.copyOf(75)))
        assertNull(receive(proof, now + 2 * hour))
        assertNull(receive(proof.clone().apply { this[5]++ }))
        assertNull(receive(proof.clone().apply { this[lastIndex]++ }))
        assertNull(RotatingPresence.verify(proof, noise(bob), signing(keyA), bob, noise(bob), now))
        assertNull(RotatingPresence.verify(proof, noise(alice), signing(keyB), bob, noise(bob), now))
        val next = offer(alice, keyA, now + hour)
        assertFalse(next.copyOfRange(4, 12).contentEquals(proof.copyOfRange(4, 12)))
        val state = AuthenticatedPeerState(PeerCapabilities.NONE, signing(keyA), proof).encode()
        assertNull(AuthenticatedPeerState.decode(state + byteArrayOf(3, 76) + proof))
        assertNull(AuthenticatedPeerState.decode(state.copyOf(state.size - 1)))
        assertNull(AnnounceV2.decode(receive(proof)!!.outgoing.payload + byteArrayOf(4, 1, -1)))
    }
}
