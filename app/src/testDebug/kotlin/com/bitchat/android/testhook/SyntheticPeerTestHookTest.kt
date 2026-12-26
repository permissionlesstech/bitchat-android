package com.bitchat.android.testhook

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.MeshCore
import com.bitchat.android.mesh.UnifiedMeshService
import com.bitchat.android.mesh.peer.PeerManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.service.MeshServiceHolder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SyntheticPeerTestHookTest {

    private lateinit var application: Application
    private lateinit var peerManager: PeerManager
    private lateinit var bluetooth: BluetoothMeshService
    private lateinit var mesh: UnifiedMeshService

    @Before
    fun setUp() {
        AppStateStore.clear()
        MeshServiceHolder.clear()
        application = ApplicationProvider.getApplicationContext()
        peerManager = PeerManager()
        bluetooth = mock()
        val meshCore = mock<MeshCore>()
        whenever(meshCore.getPeerInfo(any())).thenAnswer { peerManager.getPeerInfo(it.getArgument(0)) }
        whenever(meshCore.getPeerNickname(any())).thenAnswer { peerManager.getPeerNickname(it.getArgument(0)) }
        whenever(meshCore.removePeer(any())).thenAnswer { peerManager.removePeer(it.getArgument(0)) }
        BluetoothMeshService::class.java.getDeclaredField("meshCore").apply {
            isAccessible = true
            set(bluetooth, meshCore)
        }
        whenever(bluetooth.myPeerID).thenReturn("0011223344556677")
        whenever(bluetooth.isReusable()).thenReturn(true)
        whenever(
            bluetooth.updatePeerInfo(
                any(),
                any(),
                any(),
                any(),
                any()
            )
        ).thenAnswer { invocation ->
            peerManager.updatePeerInfo(
                peerID = invocation.getArgument(0),
                nickname = invocation.getArgument(1),
                noisePublicKey = invocation.getArgument(2),
                signingPublicKey = invocation.getArgument(3),
                isVerified = invocation.getArgument(4)
            )
        }
        whenever(bluetooth.getPeerNicknames()).thenAnswer { peerManager.getAllPeerNicknames() }
        whenever(bluetooth.getPeerInfo(any())).thenAnswer { invocation ->
            peerManager.getPeerInfo(invocation.getArgument(0))
        }
        whenever(bluetooth.getPeerFingerprint(any())).thenAnswer { invocation ->
            peerManager.getFingerprintForPeer(invocation.getArgument(0))
        }

        MeshServiceHolder.attach(bluetooth)
        mesh = MeshServiceHolder.getUnifiedOrCreate(application)
        ContactDirectory.initialize(application) { mesh }
    }

    @After
    fun tearDown() {
        peerManager.shutdown()
        MeshServiceHolder.clear()
        AppStateStore.clear()
    }

    @Test
    fun `clear extra removes synthetic peer from mesh and removes injected messages`() {
        val peerID = "synthetic-peer-1"
        val otherPeerID = "other-peer-2"
        val unrelatedPublic = BitchatMessage(
            id = "unrelated-public",
            sender = "Other",
            content = "keep me",
            timestamp = Date(1L),
            senderPeerID = otherPeerID
        )
        AppStateStore.setPeers(listOf(otherPeerID))
        AppStateStore.addPublicMessage(unrelatedPublic)

        val injectResult = SyntheticPeerHook.executeInjectSyntheticPeer(
            mesh,
            Intent().apply {
                putExtra("peer", peerID)
                putExtra("name", "Synthetic Alice")
                putExtra("mesh_message", "synthetic public hello")
                putExtra("private_message", "synthetic private hello")
            }
        )

        assertEquals("ok", injectResult.getString("status"))
        assertEquals("Synthetic Alice", mesh.getPeerNicknames()[peerID])
        assertTrue(peerID in AppStateStore.peers.value)
        assertTrue(AppStateStore.publicMessages.value.any { it.id == "testhook-synthetic-mesh-$peerID" })
        assertTrue(
            AppStateStore.privateMessages.value.values
                .flatten()
                .any { it.id == "testhook-synthetic-dm-$peerID" }
        )

        val clearResult = SyntheticPeerHook.executeInjectSyntheticPeer(
            mesh,
            Intent().apply {
                putExtra("peer", peerID)
                putExtra("clear", true)
            }
        )

        assertEquals("ok", clearResult.getString("status"))
        assertTrue(clearResult.getBoolean("cleared"))
        assertTrue(clearResult.getBoolean("mesh_peer_removed"))
        assertTrue(clearResult.getBoolean("public_message_removed"))
        assertTrue(clearResult.getBoolean("private_message_removed"))
        assertTrue(clearResult.isNull("nickname"))

        assertNull(mesh.getPeerNicknames()[peerID])
        assertNull(mesh.getPeerInfo(peerID))
        assertEquals(listOf(otherPeerID), AppStateStore.peers.value)
        assertEquals(listOf(unrelatedPublic), AppStateStore.publicMessages.value)
        assertTrue(AppStateStore.privateMessages.value.isEmpty())
    }

    @Test
    fun `empty name clears synthetic peer and injected messages`() {
        val peerID = "synthetic-peer-empty-name"

        SyntheticPeerHook.executeInjectSyntheticPeer(
            mesh,
            Intent().apply {
                putExtra("peer", peerID)
                putExtra("name", "Synthetic Bob")
                putExtra("mesh_message", "hello timeline")
                putExtra("private_message", "hello dm")
            }
        )

        val clearResult = SyntheticPeerHook.executeInjectSyntheticPeer(
            mesh,
            Intent().apply {
                putExtra("peer", peerID)
                putExtra("name", "   ")
            }
        )

        assertEquals("ok", clearResult.getString("status"))
        assertTrue(clearResult.getBoolean("cleared"))
        assertTrue(clearResult.getBoolean("mesh_peer_removed"))
        assertTrue(clearResult.getBoolean("public_message_removed"))
        assertTrue(clearResult.getBoolean("private_message_removed"))
        assertTrue(clearResult.isNull("nickname"))
        assertNull(mesh.getPeerNicknames()[peerID])
        assertFalse(peerID in AppStateStore.peers.value)
        assertTrue(AppStateStore.publicMessages.value.isEmpty())
        assertTrue(AppStateStore.privateMessages.value.isEmpty())
    }

    @Test
    fun `clearing absent synthetic peer is idempotent and reports false flags`() {
        val clearResult = SyntheticPeerHook.executeInjectSyntheticPeer(
            mesh,
            Intent().apply {
                putExtra("peer", "missing-synthetic-peer")
                putExtra("clear", true)
            }
        )

        assertEquals("ok", clearResult.getString("status"))
        assertTrue(clearResult.getBoolean("cleared"))
        assertFalse(clearResult.getBoolean("mesh_peer_removed"))
        assertFalse(clearResult.getBoolean("public_message_removed"))
        assertFalse(clearResult.getBoolean("private_message_removed"))
        assertTrue(clearResult.isNull("nickname"))
    }
}
