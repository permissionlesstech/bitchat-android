package com.bitchat.android.wifiaware

import android.app.Application
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.FragmentManager
import com.bitchat.android.mesh.MeshCore
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.service.TransportBridgeService
import com.bitchat.android.service.notifications.NotificationManager
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito.mockConstruction
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.OutputStream
import java.net.Socket
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WifiAwareWriteIsolationTest {
    private val stubs = mutableListOf<MockedConstruction<*>>()
    private lateinit var service: WifiAwareMeshService
    private lateinit var tracker: WifiAwareConnectionTracker
    private var originalScope: CoroutineScope? = null

    @Before
    fun setUp() {
        MeshServiceHolder.attach(mock<BluetoothMeshService> { on { isReusable() } doReturn true })
        stubs += mockConstruction(EncryptionService::class.java) { c, _ -> whenever(c.getIdentityFingerprint()).thenReturn("1111222233334444") }
        stubs += mockConstruction(NotificationManager::class.java)
        stubs += mockConstruction(MeshCore::class.java) { c, _ -> whenever(c.fragmentManager).thenReturn(FragmentManager()) }
        service = WifiAwareMeshService(RuntimeEnvironment.getApplication())
        WifiAwareMeshService::class.java.getDeclaredField("serviceScope").apply {
            isAccessible = true
            originalScope = get(service) as CoroutineScope
            set(service, CoroutineScope(Dispatchers.Unconfined + SupervisorJob()))
        }
        tracker = WifiAwareMeshService::class.java.getDeclaredField("connectionTracker")
            .apply { isAccessible = true }.get(service) as WifiAwareConnectionTracker
    }

    @After
    fun tearDown() {
        if (::service.isInitialized) service.stopForPanic()
        originalScope?.cancel()
        originalScope = null
        TransportBridgeService.unregister("WIFI")
        MeshServiceHolder.clear()
        stubs.asReversed().forEach(MockedConstruction<*>::close)
        stubs.clear()
    }

    @Test
    fun `stalled peer does not block healthy broadcasts and congested direct peer does not flood`() {
        val started = Semaphore(0)
        val release = Semaphore(0)
        val healthyFlushed = Semaphore(0)
        val slow = SyncedSocket(socket(onWrite = { started.release(); release.tryAcquire(10, TimeUnit.SECONDS) }), maxPendingFrames = 2, maxPendingBytes = 4_096)
        val healthy = SyncedSocket(socket(onFlush = healthyFlushed::release))
        try {
            val slowId = "2222222222222222"
            tracker.onClientConnected(slowId, slow)
            tracker.onClientConnected("3333333333333333", healthy)
            assertTrue(slow.write(byteArrayOf(1)))
            assertTrue(started.tryAcquire(2, TimeUnit.SECONDS))
            assertTrue(slow.write(byteArrayOf(2)))

            val directToSlow = packet(ByteArray(8) { 0x22.toByte() })
            service.broadcastRoutedPacket(RoutedPacket(directToSlow))
            assertEquals("Congested direct peer must not flood broadcast", 0, healthy.pendingFrameCount())
            assertEquals("Congested direct peer must not flood broadcast", 0, healthyFlushed.availablePermits())

            service.broadcastRoutedPacket(RoutedPacket(packet(SpecialRecipients.BROADCAST)))
            assertTrue("Stalled peer blocked healthy broadcast", healthyFlushed.tryAcquire(2, TimeUnit.SECONDS))
            assertEquals("Slow peer must stay blocked while healthy flushed", 2, slow.pendingFrameCount())

            slow.close()
            service.broadcastRoutedPacket(RoutedPacket(directToSlow))
            assertTrue("Closed peer did not fall back to broadcast", healthyFlushed.tryAcquire(2, TimeUnit.SECONDS))
            assertNull(tracker.getSocketForPeer(slowId))
        } finally {
            release.release(2)
            slow.close()
            healthy.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `bulk sync sends pause at backlog threshold and resume on drain or socket close`() = runTest {
        val writeStarted = Semaphore(0)
        val allowWrite = Semaphore(0)
        val slow = SyncedSocket(socket(onWrite = { writeStarted.release(); allowWrite.tryAcquire(10, TimeUnit.SECONDS) }), maxPendingFrames = 16, maxPendingBytes = 16_384)
        try {
            val slowId = "2222222222222222"
            val syncPacket = packet(ByteArray(8) { 0x22.toByte() })
            tracker.onClientConnected(slowId, slow)
            assertTrue(slow.write(byteArrayOf(1)))
            assertTrue(writeStarted.tryAcquire(2, TimeUnit.SECONDS))
            repeat(7) { assertTrue(slow.write(byteArrayOf(it.toByte()))) }

            val drainedBulk = launch { service.sendBulkToPeer(slowId, syncPacket) }
            advanceTimeBy(100); runCurrent()
            assertTrue("Bulk send must wait at backlog limit", drainedBulk.isActive)

            allowWrite.release()
            assertTrue(writeStarted.tryAcquire(2, TimeUnit.SECONDS))
            runCurrent()
            assertTrue("Bulk send did not resume after drain", drainedBulk.isCompleted)
            assertEquals(8, slow.pendingFrameCount())

            val closedBulk = launch { service.sendBulkToPeer(slowId, syncPacket) }
            advanceTimeBy(100); runCurrent()
            assertTrue("Bulk send must wait while full", closedBulk.isActive)

            slow.close()
            runCurrent()
            assertTrue("Bulk send did not release on close", closedBulk.isCompleted)
        } finally {
            allowWrite.release(16)
            slow.close()
        }
    }

    private fun packet(recipientID: ByteArray): BitchatPacket = BitchatPacket(
        type = 1u, senderID = ByteArray(8) { 0x11.toByte() }, recipientID = recipientID,
        timestamp = 1uL, payload = byteArrayOf(1, 2, 3), ttl = 5u
    )

    private fun socket(onWrite: (() -> Unit)? = null, onFlush: (() -> Unit)? = null): Socket = mock {
        on { getInputStream() } doReturn ByteArrayInputStream(byteArrayOf())
        on { getOutputStream() } doReturn object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(buffer: ByteArray, offset: Int, length: Int) { onWrite?.invoke() }
            override fun flush() { onFlush?.invoke() }
        }
    }
}
