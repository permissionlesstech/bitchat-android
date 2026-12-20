package com.bitchat.android.service

import android.app.Application
import androidx.core.app.NotificationManagerCompat
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorMode
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.panic.ProcessRestarter
import dagger.Lazy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class AppShutdownCoordinatorTest {

    @Test
    fun `reopenAfterShutdown returns false when no shutdown is in progress`() = runTest {
        val coordinator = createCoordinator(
            scope = backgroundScope,
            awaitConversations = {},
            torApplyMode = {},
            restarter = {},
            killProcess = {}
        )
        assertFalse(coordinator.reopenAfterShutdown())
    }

    @Test
    fun `quit flushes conversations, stops services, and kills process`() = runTest {
        val app = mock<Application>()
        whenever(app.packageName).thenReturn("com.bitchat.droid")
        val mesh = mock<MeshService>()
        val notifications = mock<NotificationManagerCompat>()
        var stoppedFg = 0
        var stoppedSvc = 0
        var killed = 0
        var restarted = 0

        val coordinator = createCoordinator(
            scope = backgroundScope,
            awaitConversations = {},
            torApplyMode = {},
            restarter = { restarted++ },
            killProcess = { killed++ }
        )

        coordinator.requestFullShutdownAndKill(
            app = app,
            mesh = mesh,
            notificationManager = notifications,
            stopForeground = { stoppedFg++ },
            stopService = { stoppedSvc++ }
        )
        // Second call while shutting down is ignored.
        coordinator.requestFullShutdownAndKill(
            app = app,
            mesh = mesh,
            notificationManager = notifications,
            stopForeground = { stoppedFg++ },
            stopService = { stoppedSvc++ }
        )
        runCurrent()
        advanceTimeBy(5_500)
        runCurrent()

        assertEquals(1, stoppedFg)
        assertEquals(1, stoppedSvc)
        assertEquals(1, killed)
        assertEquals(0, restarted)
        verify(mesh, times(1)).stopServices()
    }

    @Test
    fun `reopen during quit skips slow tor stop and restarts process after conversation flush`() = runTest {
        val app = mock<Application>()
        whenever(app.packageName).thenReturn("com.bitchat.droid")
        val mesh = mock<MeshService>()
        val notifications = mock<NotificationManagerCompat>()
        val conversationFlushGate = CompletableDeferred<Unit>()
        val torStopNeverCompletes = CompletableDeferred<Unit>()
        var killed = 0
        var restartFlag: Boolean? = null

        val coordinator = createCoordinator(
            scope = backgroundScope,
            awaitConversations = { conversationFlushGate.await() },
            torApplyMode = { torStopNeverCompletes.await() },
            restarter = { reopenOnlyIfInFront -> restartFlag = reopenOnlyIfInFront },
            killProcess = { killed++ }
        )

        coordinator.requestFullShutdownAndKill(
            app = app,
            mesh = mesh,
            notificationManager = notifications,
            stopForeground = {},
            stopService = {}
        )
        runCurrent()

        assertTrue(coordinator.reopenAfterShutdown())
        runCurrent()
        // Must still wait for conversation flush before restarting.
        assertEquals(null, restartFlag)

        conversationFlushGate.complete(Unit)
        advanceTimeBy(200)
        runCurrent()

        // Restarted without waiting 5s for Tor!
        assertEquals(false, restartFlag)
        assertEquals(0, killed)
    }

    private fun createCoordinator(
        scope: kotlinx.coroutines.CoroutineScope,
        awaitConversations: suspend () -> Unit,
        torApplyMode: suspend () -> Unit,
        restarter: (Boolean) -> Unit,
        killProcess: () -> Unit
    ): AppShutdownCoordinator {
        val relayManager = mock<NostrRelayManager>()
        val powerManager = mock<PowerManager>()
        return AppShutdownCoordinator(
            relayManager = Lazy { relayManager },
            powerManager = Lazy { powerManager },
            restarter = Lazy { ProcessRestarter(restarter) },
            stopTor = { torApplyMode() },
            awaitConversations = awaitConversations,
            clearAppState = {},
            scope = scope,
            killProcess = killProcess
        )
    }
}
