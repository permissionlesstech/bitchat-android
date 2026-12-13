package com.bitchat.android.crypto

import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.RotatingPresence
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PeerStateIdentityTest {
    private var noise = X25519PrivateKeyParameters(ByteArray(32) { 1 }, 0)
    private var signing = Ed25519PrivateKeyParameters(ByteArray(32) { 2 }, 0)
    private var now = 3_600_000L
    private val identity = PeerStateIdentity(
        signingPublicKey = { signing.generatePublicKey().encoded },
        rotationBinding = {
            RotatingPresence.binding(noise.encoded, noise.generatePublicKey().encoded, { message ->
                Ed25519Signer().run {
                    init(true, signing)
                    update(message, 0, message.size)
                    generateSignature()
                }
            }, now)
        }
    )

    private fun verifyCurrent(state: AuthenticatedPeerState): Boolean {
        val binding = checkNotNull(state.rotationBinding)
        val epoch = ByteBuffer.wrap(binding).int.toUInt()
        val alias = binding.copyOfRange(4, 12)
        return epoch == RotatingPresence.epochAt(now) &&
            alias.contentEquals(PeerIdRotation.peerId(PeerIdRotation.rotationSecret(noise.encoded), epoch)) &&
            PeerIdRotation.verifyBindingSignature(
                binding.copyOfRange(12, 76), state.signingPublicKey, epoch, alias, noise.generatePublicKey().encoded
            )
    }

    @Test
    fun wipeCannotPairNewNoiseKeysWithOldSigningKey() {
        val before = identity.localPeerState(includeRotation = true)
        assertTrue(verifyCurrent(before))
        val swappedNoise = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val wipe = executor.submit<Boolean> {
                identity.replace {
                    noise = X25519PrivateKeyParameters(ByteArray(32) { 3 }, 0)
                    now += 3_600_000L
                    swappedNoise.countDown()
                    check(resume.await(5, TimeUnit.SECONDS))
                    signing = Ed25519PrivateKeyParameters(ByteArray(32) { 4 }, 0)
                    true
                }
            }
            assertTrue(swappedNoise.await(5, TimeUnit.SECONDS))
            assertThrows(IllegalStateException::class.java) { identity.localPeerState(includeRotation = true) }
            assertNull(identity.read { true })
            resume.countDown()
            assertTrue(wipe.get(5, TimeUnit.SECONDS))
        } finally {
            resume.countDown()
            executor.shutdownNow()
        }
        val after = identity.localPeerState(includeRotation = true)
        assertTrue(verifyCurrent(after))
        assertArrayEquals(signing.generatePublicKey().encoded, after.signingPublicKey)
        assertFalse(before.signingPublicKey.contentEquals(after.signingPublicKey))
        assertFalse(verifyCurrent(before))
    }

    @Test
    fun failedWipeRemainsClosedUntilSuccessfulReplacement() {
        assertFalse(identity.replace { false })
        assertThrows(IllegalStateException::class.java) { identity.localPeerState(includeRotation = true) }
        assertTrue(identity.replace { true })
        assertNull(identity.localPeerState(includeRotation = false).rotationBinding)
        assertTrue(verifyCurrent(identity.localPeerState(includeRotation = true)))
    }
}
