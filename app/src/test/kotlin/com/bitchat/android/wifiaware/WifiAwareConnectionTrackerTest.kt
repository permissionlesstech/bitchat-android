package com.bitchat.android.wifiaware

import android.net.ConnectivityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.Socket

class WifiAwareConnectionTrackerTest {
    @Test
    fun `compare and rebind rejects stale observed socket after replacement`() {
        val tracker = tracker()
        val observedSocket = syncedSocket()
        val replacementSocket = syncedSocket()
        tracker.onClientConnected("provisional", observedSocket)
        tracker.onClientConnected("provisional", replacementSocket)

        assertFalse(
            tracker.rebindPeerIdIfCurrent(
                previousPeerId = "provisional",
                resolvedPeerId = "canonical",
                expectedSocket = observedSocket
            )
        )
        assertSame(replacementSocket, tracker.getSocketForPeer("provisional"))
        assertNull(tracker.getSocketForPeer("canonical"))

        assertTrue(
            tracker.rebindPeerIdIfCurrent(
                previousPeerId = "provisional",
                resolvedPeerId = "canonical",
                expectedSocket = replacementSocket
            )
        )
        assertSame(replacementSocket, tracker.getSocketForPeer("canonical"))
        assertSame(replacementSocket, tracker.getSocketForPeer("provisional"))
    }

    @Test
    fun `observed provisional socket cannot displace existing canonical socket`() {
        val tracker = tracker()
        val provisionalSocket = syncedSocket()
        val canonicalSocket = syncedSocket()
        tracker.onClientConnected("provisional", provisionalSocket)
        tracker.onClientConnected("canonical", canonicalSocket)

        assertFalse(
            tracker.rebindPeerIdIfCurrent(
                previousPeerId = "provisional",
                resolvedPeerId = "canonical",
                expectedSocket = provisionalSocket
            )
        )
        assertSame(provisionalSocket, tracker.getSocketForPeer("provisional"))
        assertSame(canonicalSocket, tracker.getSocketForPeer("canonical"))
        assertTrue("Rejected promotion must not alias the provisional ID", tracker.canonicalPeerId("provisional") == "provisional")
    }

    @Test
    fun `disconnectIfCurrent refuses stale socket and removes current canonical socket`() {
        val tracker = tracker()
        val oldSocket = mock<SyncedSocket>()
        val newSocket = mock<SyncedSocket>()
        tracker.onClientConnected("provisional", oldSocket)
        assertTrue(tracker.rebindPeerIdIfCurrent("provisional", "canonical", oldSocket))
        tracker.onClientConnected("canonical", newSocket)
        verify(oldSocket).close()

        assertNull(tracker.disconnectIfCurrent("provisional", oldSocket))
        assertNull(tracker.disconnectIfCurrent("provisional", null))
        assertSame(newSocket, tracker.getSocketForPeer("canonical"))
        verify(newSocket, never()).close()

        assertEquals("canonical", tracker.disconnectIfCurrent("provisional", newSocket))
        assertNull(tracker.getSocketForPeer("canonical"))
        assertEquals("provisional", tracker.canonicalPeerId("provisional"))
        verify(newSocket).close()

        val pendingServer = mock<ServerSocket>()
        tracker.addServerSocket("pending", pendingServer)
        assertEquals("pending", tracker.disconnectIfCurrent("pending", null))
        verify(pendingServer).close()
    }

    @Test
    fun `pending frame backlog reports direct peer depth and busiest fallback`() {
        val tracker = tracker()
        tracker.onClientConnected("slow", mock { on { pendingFrameCount() } doReturn 2 })
        tracker.onClientConnected("healthy", mock { on { pendingFrameCount() } doReturn 0 })

        assertEquals(2, tracker.pendingFrameBacklog("slow"))
        assertEquals(0, tracker.pendingFrameBacklog("healthy"))
        assertEquals(2, tracker.pendingFrameBacklog("missing"))
        assertEquals(2, tracker.pendingFrameBacklog())
    }

    private fun tracker(): WifiAwareConnectionTracker = WifiAwareConnectionTracker(
        CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        mock<ConnectivityManager>()
    )

    private fun syncedSocket(): SyncedSocket {
        val raw = mock<Socket> {
            on { getInputStream() } doReturn ByteArrayInputStream(byteArrayOf())
            on { getOutputStream() } doReturn ByteArrayOutputStream()
        }
        return SyncedSocket(raw)
    }
}
