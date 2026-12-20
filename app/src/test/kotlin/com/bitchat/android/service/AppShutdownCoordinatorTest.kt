package com.bitchat.android.service

import android.app.Application
import androidx.core.app.NotificationManagerCompat
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorMode
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.panic.ProcessRestarter
import com.bitchat.android.services.AppStateStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify

/**
 * A quit ends the process. Opening the app while the quit is still tearing things down does not
 * undo the teardown: the quit finishes and the app starts again in a new process.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppShutdownCoordinatorTest {
    private val relays = mock<NostrRelayManager>()
    private val power = mock<PowerManager>()
    private val store = mock<AppStateStore>()
    private val notifications = mock<NotificationManagerCompat>()
    private val app = mock<Application>()

    // Tor's stop does not return until the test ends, like a stop that outlasts the wait.
    private val torStopped = CompletableDeferred<Unit>()
    private val tor = mock<ArtiTorManager> {
        onBlocking { applyMode(any(), eq(TorMode.OFF)) } doSuspendableAnswer { torStopped.await() }
    }

    private val ended = mutableListOf<String>()
    private var serviceStops = 0

    private fun TestScope.coordinator() = AppShutdownCoordinator(
        relayManager = { relays },
        torManager = { tor },
        powerManager = { power },
        appStateStore = { store },
        restarter = { ProcessRestarter { onlyIfInFront -> ended += if (onlyIfInFront) "restart if in front" else "restart" } },
        scope = this,
        killProcess = { ended += "kill" },
    )

    /** Lets the stubbed Tor stop return, so the test leaves no coroutine behind. */
    private fun releaseTor() = torStopped.complete(Unit)

    private fun AppShutdownCoordinator.quit() = requestFullShutdownAndKill(
        app = app,
        mesh = null,
        notificationManager = notifications,
        stopForeground = {},
        stopService = { serviceStops++ },
    )

    @Test
    fun `a quit nobody interrupts tears down, waits and kills the process`() = runTest {
        val coordinator = coordinator()

        coordinator.quit()
        runCurrent()

        verify(relays).disconnect()
        verify(power).shutdown()
        verify(store).clear()
        assertTrue("nothing ends while the teardown is given its time", ended.isEmpty())

        advanceUntilIdle()

        assertEquals(listOf("kill"), ended)
        assertEquals(1, serviceStops)
        releaseTor()
    }

    @Test
    fun `opening the app during a quit restarts the process instead of reviving it`() = runTest {
        val coordinator = coordinator()
        coordinator.quit()
        runCurrent()

        assertTrue("the opener is told the process is ending", coordinator.reopenAfterShutdown())
        advanceUntilIdle()

        assertEquals(listOf("restart"), ended)
        // Torn down once and never brought back: the new process starts everything itself.
        verify(relays).disconnect()
        verify(relays, never()).connect()
        verify(power).shutdown()
        verify(power, never()).start()
        verify(tor, times(1)).applyMode(any(), any())
        assertEquals("a service that was asked to start is not stopped, only left behind", 0, serviceStops)
        releaseTor()
    }

    @Test
    fun `a restart does not wait for Tor to finish stopping`() = runTest {
        val coordinator = coordinator()
        coordinator.quit()
        runCurrent()

        coordinator.reopenAfterShutdown()
        runCurrent()
        // Only the short settle delay is left, not the five seconds a stuck Tor stop would take.
        testScheduler.advanceTimeBy(1_000)
        runCurrent()

        assertEquals(listOf("restart"), ended)
        releaseTor()
    }

    @Test
    fun `with no quit under way opening the app changes nothing`() = runTest {
        val coordinator = coordinator()

        assertFalse(coordinator.reopenAfterShutdown())
        advanceUntilIdle()

        assertTrue(ended.isEmpty())
    }

    @Test
    fun `a second quit during the first does not tear down twice`() = runTest {
        val coordinator = coordinator()
        coordinator.quit()
        runCurrent()
        coordinator.quit()
        advanceUntilIdle()

        verify(power, times(1)).shutdown()
        assertEquals(listOf("kill"), ended)
        releaseTor()
    }
}
