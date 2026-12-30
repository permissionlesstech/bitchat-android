package com.bitchat.android.mesh

import android.app.Application
import com.bitchat.android.model.BitchatMessage
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class UnifiedMeshServiceDelegateTest {

    /** A transport that still sees a screen does not notify, so its message has to get there. */
    @Test
    fun `a message that arrives while the screen leaves still reaches it`() {
        val screen = mock<MeshDelegate>()
        val bluetooth = mock<BluetoothMeshService>()
        val service = UnifiedMeshService(RuntimeEnvironment.getApplication(), bluetooth)
        service.delegate = screen
        val message = BitchatMessage(sender = "alice", content = "hi", timestamp = Date(0))
        doAnswer { service.didReceiveMessage(message) }.whenever(bluetooth).delegate = null

        service.delegate = null

        verify(screen).didReceiveMessage(message)
        assertNull(service.delegate)
    }

    @Test
    fun `a refresh racing with detach cannot restore a stale screen`() {
        val bluetooth = mock<BluetoothMeshService>()
        val service = UnifiedMeshService(RuntimeEnvironment.getApplication(), bluetooth)
        service.delegate = mock()
        val published = AtomicReference<BluetoothMeshDelegate?>()
        val publishing = CountDownLatch(1)
        val detaching = CountDownLatch(1)
        doAnswer {
            publishing.countDown()
            assertTrue(detaching.await(5, TimeUnit.SECONDS))
            published.set(service)
        }.whenever(bluetooth).delegate = service
        doAnswer { published.set(null) }.whenever(bluetooth).delegate = null

        val worker = Executors.newSingleThreadExecutor()
        try {
            val refresh = worker.submit { service.refreshDelegates() }
            assertTrue(publishing.await(5, TimeUnit.SECONDS))
            detaching.countDown()
            service.delegate = null
            refresh.get(5, TimeUnit.SECONDS)
            assertNull(published.get())
        } finally {
            worker.shutdownNow()
        }
    }
}
