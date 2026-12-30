package com.bitchat.android.wifiaware

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.NetworkRequest
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.SubscribeDiscoverySession
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.FragmentManager
import com.bitchat.android.mesh.MeshCore
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.service.notifications.NotificationManager
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockConstruction
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WifiAwareServerReadyPortValidationTest {

    @Test
    fun `invalid ports leave discovery state and pending server offers intact`() = withService { service, cm, handle ->
        val tracker = WifiAwareMeshService::class.java.getDeclaredField("connectionTracker")
            .apply { isAccessible = true }.get(service) as WifiAwareConnectionTracker
        val serverSocket = mock<ServerSocket> { on { isClosed } doReturn false }
        tracker.addServerSocket(PENDING_SERVER_PEER_ID, serverSocket)
        tracker.addNetworkCallback(PENDING_SERVER_PEER_ID, mock())
        val peerHandle = mock<PeerHandle>()

        for (port in listOf(0, -1, Int.MIN_VALUE, 65536, Int.MAX_VALUE)) {
            handle(peerHandle, serverReadyPayload(port, REMOTE_CLIENT_PEER_ID))
        }

        assertTrue(service.getDiscoveredPeerIds().isEmpty())
        assertTrue(PENDING_SERVER_PEER_ID in tracker.pendingServerDataPathPeerIds())
        verify(serverSocket, never()).close()
        verify(cm, never()).requestNetwork(any<NetworkRequest>(), any<ConnectivityManager.NetworkCallback>(), any<Int>())
    }

    @Test
    fun `valid boundary ports discover peer and request network`() {
        for (port in listOf(1, 65535)) {
            withService { service, cm, handle ->
                handle(mock(), serverReadyPayload(port, REMOTE_CLIENT_PEER_ID))

                assertEquals(setOf(REMOTE_CLIENT_PEER_ID), service.getDiscoveredPeerIds())
                verify(cm).requestNetwork(any<NetworkRequest>(), any<ConnectivityManager.NetworkCallback>(), any<Int>())
            }
        }
    }

    private fun serverReadyPayload(port: Int, peerId: String): ByteArray =
        peerId.toByteArray(Charsets.UTF_8).let { bytes ->
            ByteBuffer.allocate(Int.SIZE_BYTES + bytes.size).order(ByteOrder.BIG_ENDIAN)
                .putInt(port).put(bytes).array()
        }

    private fun withService(
        block: (WifiAwareMeshService, ConnectivityManager, (PeerHandle, ByteArray) -> Unit) -> Unit
    ) {
        val cm = mock<ConnectivityManager>()
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.CONNECTIVITY_SERVICE) cm else super.getSystemService(name)
        }
        MeshServiceHolder.attach(mock<BluetoothMeshService> { on { isReusable() } doReturn true })
        var service: WifiAwareMeshService? = null
        try {
            mockConstruction(EncryptionService::class.java) { crypto, _ ->
                whenever(crypto.getIdentityFingerprint()).thenReturn(LOCAL_PEER_ID)
            }.use {
                mockConstruction(NotificationManager::class.java).use {
                    mockConstruction(MeshCore::class.java) { core, _ ->
                        whenever(core.fragmentManager).thenReturn(FragmentManager())
                    }.use {
                        service = WifiAwareMeshService(context).also { created ->
                            WifiAwareMeshService::class.java.getDeclaredField("subscribeSession")
                                .apply { isAccessible = true }.set(created, mock<SubscribeDiscoverySession>())
                            val handleServerReady = WifiAwareMeshService::class.java.getDeclaredMethod(
                                "handleServerReady", PeerHandle::class.java, ByteArray::class.java
                            ).apply { isAccessible = true }
                            block(created, cm) { peer, payload -> handleServerReady.invoke(created, peer, payload) }
                        }
                    }
                }
            }
        } finally {
            service?.stopForPanic()
            WifiAwareController.publishDebugSnapshot(emptyMap(), emptyMap(), emptySet())
            MeshServiceHolder.clear()
        }
    }

    private companion object {
        const val LOCAL_PEER_ID = "1111222233334444"
        const val REMOTE_CLIENT_PEER_ID = "0000111122223333"
        const val PENDING_SERVER_PEER_ID = "2222333344445555"
    }
}
