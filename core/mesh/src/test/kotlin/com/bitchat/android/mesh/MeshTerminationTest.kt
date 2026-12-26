package com.bitchat.android.mesh

import android.app.Application
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.noise.AuthenticatedNoiseSession
import com.bitchat.android.noise.NoisePeerIdentity
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What may still leave the mesh, on its own transport and over the bridge, once it was stopped. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MeshTerminationTest : MeshCoreTestRig() {

    private val noiseKey = ByteArray(32) { 4 }
    private val peer = NoisePeerIdentity.derivePeerID(noiseKey)!!

    @Test
    fun `prepared media is sent on every transport while the mesh runs`() = withCore { core ->
        val transfer = readyTransfer(core)

        assertTrue(transfer.commit())

        assertEquals("transfer", transport.broadcasts.single().transferId)
        assertEquals("transfer", otherTransport.broadcasts.single().transferId)
    }

    @Test
    fun `prepared media reaches no transport once the mesh was stopped`() {
        val endings = mapOf<String, (MeshCore) -> Unit>(
            "stopped" to { it.stopCore() },
            "terminated" to { it.terminate() },
            "panic" to { it.stopForPanic() }
        )
        endings.forEach { (name, end) ->
            withCore { core ->
                val transfer = readyTransfer(core)

                end(core)

                assertFalse(name, transfer.commit())
                advanceUntilIdle()
                assertNothingSent(name)
            }
        }
    }

    /** Prepares a transfer that only waits for [PreparedPrivateMediaTransfer.commit]. */
    private fun TestScope.readyTransfer(core: MeshCore): PreparedPrivateMediaTransfer {
        val session = AuthenticatedNoiseSession(noiseKey, ByteArray(32) { 5 })
        whenever(encryption.getAuthenticatedSession(peer)).thenReturn(session)
        whenever(encryption.withAuthenticatedSession(eq(peer), eq(session), any())).thenAnswer {
            it.getArgument<() -> Boolean>(2)()
        }
        core.startCore()
        val file = BitchatFilePacket("photo.jpg", 1, "image/jpeg", byteArrayOf(1))
        fun prepare() = core.prepareFilePrivate(peer, file, "transfer", allowLegacyFallback = true)

        assertEquals(PrivateMediaPreparation.AwaitingPeerState, prepare())
        // The peer never proves what it supports, so the consent to the older format applies.
        advanceUntilIdle()
        val ready = prepare() as PrivateMediaPreparation.Ready
        assertNothingSent("preparing")
        return ready.transfer
    }

    private fun assertNothingSent(message: String) {
        assertTrue(message, transport.broadcasts.isEmpty())
        assertTrue(message, otherTransport.broadcasts.isEmpty())
        assertTrue(message, otherTransport.reported.isEmpty())
    }
}
