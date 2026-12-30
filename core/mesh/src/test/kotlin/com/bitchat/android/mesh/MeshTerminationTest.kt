package com.bitchat.android.mesh

import android.app.Application
import com.bitchat.android.mesh.engine.MeshDispatcher
import kotlinx.coroutines.CompletableDeferred
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.noise.AuthenticatedNoiseSession
import com.bitchat.android.noise.NoisePeerIdentity
import com.bitchat.android.protocol.MessageType
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What may still leave the mesh, on its own transport and over the bridge, once it was stopped. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MeshTerminationTest : MeshCoreTestRig() {

    private val noiseKey = ByteArray(32) { 4 }
    private val peer = NoisePeerIdentity.derivePeerID(noiseKey)!!

    @After
    fun removeBridge() {
        MeshBridgeTraffic.handler = null
    }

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

    @Test
    fun `everything still queued when the mesh ends is dropped on every transport`() {
        val reported = mutableListOf<String>()
        val hooks = MeshHooks(onReadReceiptSent = { reported += it })
        val bridge = mock<MeshBridgeTrafficHandler>()
        whenever(bridge.runtimeCapabilities()).thenReturn(PeerCapabilities.NONE)
        whenever(bridge.captureOutboundPolicy()).thenReturn(BridgeOutboundPolicy.ALLOWED)
        MeshBridgeTraffic.handler = bridge
        whenever(encryption.hasEstablishedSession(PEER)).thenReturn(true)

        withCore(hooks) { core ->
            launch { sendEverything(core) }
            advanceUntilIdle()
            assertEquals("every kind leaves a running mesh", SENT_KINDS, transport.broadcasts.kinds())
            assertEquals(SENT_KINDS, (otherTransport.broadcasts + otherTransport.reported).kinds())
            verify(bridge).onOutgoingPublicMeshMessage(any(), any(), any(), anyOrNull(), any())
        }
        transport.broadcasts.clear()
        otherTransport.broadcasts.clear()
        otherTransport.reported.clear()
        reported.clear()
        clearInvocations(bridge, gossip)

        withCore(hooks) { core ->
            launch {
                sendEverything(core)
                assertNothingSent("waiting for the scope")
                core.terminate()
            }
            advanceUntilIdle()
            assertNothingSent("ended")
            assertTrue(reported.isEmpty())
            verify(gossip, never()).onPublicPacketSeen(any())
            verify(bridge, never()).onOutgoingPublicMeshMessage(any(), any(), any(), anyOrNull(), any())
        }
    }

    @Test
    fun `an ended mesh takes no new work from the app or from other transports`() = withCore { core ->
        core.sendMessage("before")
        val forwarded = transport.broadcasts.single()
        core.terminate()
        transport.broadcasts.clear()
        otherTransport.broadcasts.clear()

        sendEverything(core)
        core.sendAnnouncementToPeer(PEER)
        core.sendLeaveAnnouncement()
        core.sendFromBridge(forwarded)
        assertFalse(core.sendFromBridgeAndReport(forwarded))
        assertFalse(core.sendNoiseHandshake(PEER, byteArrayOf(1)))
        advanceUntilIdle()

        assertNothingSent("ended")
    }

    @Test
    fun `a suspended bulk send does not start a new bridge write after termination`() = withCore { core ->
        core.startCore()
        core.sendMessage("sample")
        val packet = transport.broadcasts.single().packet
        val dispatcher = MeshDispatcher(transport) { core.isTerminated }
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        transport.waitForBulk = { entered.complete(Unit); resume.await() }
        val send = launch { dispatcher.sendBulkToPeer(PEER, packet) }
        entered.await()
        core.terminate()
        resume.complete(Unit)
        send.join()
        assertTrue(otherTransport.unicasts.isEmpty())
    }

    @Test
    fun noBridgeAfterControlWait() = withCore { core ->
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        transport.waitForControl = { entered.complete(Unit); resume.await() }
        whenever(encryption.hasEstablishedSession(PEER)).thenReturn(true)
        core.startCore()
        core.sendReadReceipt("mid-flight", PEER, "me")
        entered.await()
        core.terminate()
        resume.complete(Unit)
        advanceUntilIdle()
        assertEquals("bridged after termination", 0, otherTransport.reported.size)
    }

    @Test
    fun noInterceptorAfterTermination() {
        var intercepted = 0
        withCore(MeshHooks(readReceiptInterceptor = { _, _ -> intercepted++; true })) { core ->
            core.startCore()
            launch {
                core.sendReadReceipt("waiting", PEER, "me")
                assertEquals("not started", 0, intercepted)
                core.terminate()
            }
            advanceUntilIdle()
            assertEquals("intercepted after termination", 0, intercepted)
        }
    }

    @Test
    fun noBridgeAfterStopThenShutdown() = withCore { core ->
        core.startCore()
        core.sendLeaveAnnouncement()
        core.stopCore()
        core.shutdown()
        otherTransport.broadcasts.clear()
        transport.accepts = false
        core.sendAnnouncementToPeer(PEER)
        assertEquals("bridged after full shutdown", 0, otherTransport.broadcasts.size)
    }

    private fun sendEverything(core: MeshCore) {
        core.sendMessage("public")
        core.sendFileBroadcast(BitchatFilePacket("photo.jpg", 1, "image/jpeg", byteArrayOf(1)))
        core.sendPrivateMessage("private", PEER, "peer", "id-1")
        core.sendReadReceipt("id-2", PEER, "me")
        core.broadcastGroupMessage(byteArrayOf(2))
        core.sendNostrCarrier(byteArrayOf(3))
        core.sendBroadcastAnnounce()
        core.sendVoiceFrame(null, byteArrayOf(4))
        core.sendVideoFrame(null, byteArrayOf(5))
    }

    private fun List<RoutedPacket>.kinds() = map { MessageType.fromValue(it.packet.type)!! }.toSet()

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

    private companion object {
        val SENT_KINDS = setOf(
            MessageType.MESSAGE,
            MessageType.FILE_TRANSFER,
            MessageType.NOISE_ENCRYPTED,
            MessageType.GROUP_MESSAGE,
            MessageType.NOSTR_CARRIER,
            MessageType.ANNOUNCE,
            MessageType.VOICE_FRAME,
            MessageType.VIDEO_FRAME
        )
    }
}
