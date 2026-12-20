package com.bitchat.android.mesh

import com.bitchat.android.noise.NoiseHandshakeRecoveryRequest
import com.bitchat.android.noise.NoisePeerIdentity
import com.bitchat.android.noise.NoiseSessionManager
import com.bitchat.android.noise.southernstorm.protocol.Noise
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseHandshakeRecoveryDispatcherTest {
    private val localIdentity = identity()
    private val remotePeerID = NoisePeerIdentity.derivePeerID(identity().second)!!
    private var nowMs = 1_000_000L
    private val manager = NoiseSessionManager(
        localStaticPrivateKey = localIdentity.first,
        localStaticPublicKey = localIdentity.second,
        localPeerID = NoisePeerIdentity.derivePeerID(localIdentity.second)!!,
        clock = { nowMs }
    )
    private val requests = mutableListOf<NoiseHandshakeRecoveryRequest>()
    private val sent = mutableListOf<String>()
    private var reachable = true
    private val dispatcher = NoiseHandshakeRecoveryDispatcher(
        isPeerReachable = { reachable },
        prepare = manager::prepareHandshakeRecovery,
        cancel = manager::cancelHandshakeRecovery,
        sendHandshake = { peerID, _ -> sent += peerID }
    )

    init {
        manager.onHandshakeRecoveryRequired = { requests += it }
    }

    @After
    fun tearDown() {
        manager.shutdown()
    }

    @Test
    fun `reachable peer receives one retry after a timeout`() {
        timeOutRetryingHandshake()

        dispatcher.handle(requests.single())
        dispatcher.handle(requests.single())

        assertEquals(listOf(remotePeerID), sent)
        assertTrue(manager.getSession(remotePeerID)!!.isHandshaking())
    }

    @Test
    fun `departed peer cancels the retry`() {
        timeOutRetryingHandshake()
        reachable = false

        dispatcher.handle(requests.single())
        reachable = true
        dispatcher.handle(requests.single())

        assertTrue(sent.isEmpty())
        assertNull(manager.getSession(remotePeerID))
    }

    private fun timeOutRetryingHandshake() {
        manager.initiateHandshake(remotePeerID, retryOnTimeout = true)
        nowMs += 11_000
        manager.cleanupStaleHandshakes()
        assertEquals(1, requests.size)
    }

    private fun identity(): Pair<ByteArray, ByteArray> {
        val dh = Noise.createDH("25519")
        return try {
            dh.generateKeyPair()
            val privateKey = ByteArray(32)
            val publicKey = ByteArray(32)
            dh.getPrivateKey(privateKey, 0)
            dh.getPublicKey(publicKey, 0)
            privateKey to publicKey
        } finally {
            dh.destroy()
        }
    }
}
