package com.bitchat.android.mesh

import android.app.Application
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.sync.GossipSyncManager
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Where a transport may differ from the others: its [MeshPolicy], [MeshHooks] and gossip source. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MeshPolicyTest : MeshCoreTestRig() {

    @Test
    fun `a packet the transport did not take is bridged unless the transport objects`() = withCore { core ->
        transport.accepts = false
        core.sendMessage("bridged")
        assertEquals(1, otherTransport.broadcasts.size)

        transport.bridgesUnsentPackets = false
        core.sendMessage("not bridged")
        assertEquals(1, otherTransport.broadcasts.size)
        assertFalse(core.sendNoiseHandshake(PEER, byteArrayOf(1)))
    }

    @Test
    fun `a switched off transport reports nothing and reaches nobody`() {
        val reported = mutableListOf<String>()
        withCore(MeshHooks(onReadReceiptSent = { reported += it })) { core ->
            core.startCore()
            core.addOrUpdatePeer(PEER, "peer")
            assertTrue(core.isPeerReachable(PEER))

            transport.isEnabled = false
            assertFalse(core.isPeerReachable(PEER))
            core.sendReadReceipt("message-1", PEER, "me")
            advanceUntilIdle()
            assertTrue(transport.broadcasts.isEmpty())
            assertTrue(otherTransport.reported.isEmpty())
            assertTrue(reported.isEmpty())
        }
    }

    @Test
    fun `a stopped mesh keeps showing its peers unless its policy hides them`() {
        withCore { core ->
            core.addOrUpdatePeer(PEER, "peer")
            assertEquals(listOf(PEER), AppStateStore.peers.value)
        }
        AppStateStore.clear()
        withCore(policy = MeshPolicy(hidePeersWhileInactive = true)) { core ->
            core.delegate = delegate
            core.addOrUpdatePeer(PEER, "peer")
            assertTrue(AppStateStore.peers.value.isEmpty())
            verify(delegate, never()).didUpdatePeerList(listOf(PEER))

            core.startCore()
            core.refreshPeerList()
            assertEquals(listOf(PEER), AppStateStore.peers.value)
        }
    }

    @Test
    fun `a handshake starts before the call returns when the policy asks for it`() {
        whenever(encryption.initiateHandshake(PEER, retryOnTimeout = true)).thenReturn(byteArrayOf(5))
        withCore { core ->
            launch {
                core.initiateNoiseHandshake(PEER)
                assertTrue("handed to the scope", transport.broadcasts.isEmpty())
            }
            runCurrent()
            assertEquals(1, transport.broadcasts.size)
        }
        transport.broadcasts.clear()
        withCore(policy = MeshPolicy(startHandshakesInline = true)) { core ->
            launch {
                core.initiateNoiseHandshake(PEER)
                assertEquals(MessageType.NOISE_HANDSHAKE.value, transport.broadcasts.single().packet.type)
            }
        }
    }

    @Test
    fun `links read from the radio are published only for verified peers of a running mesh`() {
        val linked = mutableSetOf(PEER, UNVERIFIED)
        withCore(policy = MeshPolicy(hasDirectLink = { it in linked })) { core ->
            core.addOrUpdatePeer(UNVERIFIED, "unverified")
            core.updatePeerInfo(PEER, "peer", ByteArray(32) { 4 }, ByteArray(32) { 5 }, isVerified = true)
            core.refreshPeerList()
            assertTrue("not running", AppStateStore.directPeers.value.isEmpty())

            core.startCore()
            core.refreshPeerList()
            assertEquals(setOf(PEER), AppStateStore.directPeers.value)

            linked.clear()
            core.refreshPeerList()
            assertTrue(AppStateStore.directPeers.value.isEmpty())
        }
    }

    @Test
    fun `private media of a mesh that is not running is never prepared for sending`() = withCore { core ->
        val file = BitchatFilePacket("photo.jpg", 1, "image/jpeg", byteArrayOf(1))
        val prepared = core.prepareFilePrivate(PEER, file, "transfer", allowLegacyFallback = false)
        assertSame(PrivateMediaPreparation.NeedsHandshake, prepared)
        assertTrue(transport.broadcasts.isEmpty())
    }

    @Test
    fun `a removed peer is reported before its session is dropped`() {
        val removed = mutableListOf<String>()
        val hooks = MeshHooks(
            onPeerRemoved = {
                verify(encryption, never()).removePeer(any())
                removed += it
            }
        )
        withCore(hooks) { core ->
            core.addOrUpdatePeer(PEER, "peer")
            core.removePeer(PEER)
            assertEquals(listOf(PEER), removed)
            verify(encryption).removePeer(PEER)
        }
    }

    @Test
    fun `panic stops the radio and then the sessions before anything is wiped`() = withCore { core ->
        core.startCore()
        core.addOrUpdatePeer(PEER, "peer")
        val steps = mutableListOf<String>()
        core.stopForPanic(
            stopRadio = {
                assertTrue(core.isTerminated)
                assertNotNull(core.getPeerInfo(PEER))
                steps += "radio"
            },
            endSessions = {
                verify(gossip, never()).clear(any())
                steps += "sessions"
            }
        )
        assertEquals(listOf("radio", "sessions"), steps)
        verify(gossip).clear(wipeArchive = true)
    }

    @Test
    fun `panic wipes everything even when the radio and the sessions fail to stop`() = withCore { core ->
        core.addOrUpdatePeer(PEER, "peer")
        core.stopForPanic(stopRadio = { error("radio") }, endSessions = { error("sessions") })
        assertNull(core.getPeerInfo(PEER))
        verify(gossip).clear(wipeArchive = true)
    }

    @Test
    fun `a terminated mesh ignores packets and cannot start again`() = withCore { core ->
        core.startCore()
        var insideTermination = false
        core.terminate { insideTermination = core.isTerminated }
        assertTrue(insideTermination)
        core.startCore()
        assertFalse(core.isActive)
        core.sendMessage("late")
        verify(gossip, never()).onPublicPacketSeen(any())
    }

    @Test
    fun `a gossip manager built from the core's peers is run by its builder`() {
        val built = mock<GossipSyncManager>()
        var peers: MeshGossipSource.Peers? = null
        val source = MeshGossipSource.Built {
            peers = it
            built
        }
        withCore(gossipSource = source) { core ->
            core.addOrUpdatePeer(PEER, "peer")
            assertSame(built, core.gossipSyncManager)
            assertEquals("peer", peers?.peerManager?.getPeerNickname(PEER))

            core.startCore()
            core.stopCore()
            core.stopForPanic()
            verify(built, never()).start()
            verify(built, never()).stop()
            verify(built, never()).delegate = any()
            verify(built).clear(wipeArchive = true)
        }
    }

    private companion object {
        const val UNVERIFIED = "3333333333333333"
    }
}
