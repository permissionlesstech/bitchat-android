package com.bitchat.android.service

import android.Manifest
import android.app.Application
import android.app.Service
import android.content.Intent
import com.bitchat.android.R
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.bluetooth.PowerManager
import com.bitchat.android.nostr.relay.NostrRelayManager
import com.bitchat.android.panic.PanicMarker
import com.bitchat.android.panic.ProcessRestarter
import com.bitchat.android.panic.StartupWipe
import com.bitchat.android.panic.WipeResult
import dagger.Lazy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockConstruction
import org.mockito.kotlin.any
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MeshForegroundServiceRestartTest {

    private val context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        MeshServicePreferences.init(context)
        MeshServicePreferences.setBackgroundEnabled(true)
        MeshServiceHolder.clear()
    }

    @After
    fun tearDown() {
        StartupWipe.resetForTest()
        PanicMarker.clearPending(context)
        MeshServiceHolder.clear()
    }

    @Test
    fun `ACTION_START arriving after ACTION_STOP restarts the peer-count observer job`() {
        val bluetooth = mock<BluetoothMeshService> { on { isReusable() } doReturn true }
        MeshServiceHolder.attach(bluetooth)
        val service = createService()

        mockConstruction(PeerAvailabilityNotifier::class.java).use {
            service.onCreate()
            try {
                service.onStartCommand(Intent(MeshForegroundService.ACTION_START), 0, 1)
                val firstJob = getUpdateJob(service)
                assertTrue(firstJob?.isActive == true)

                service.onStartCommand(Intent(MeshForegroundService.ACTION_STOP), 0, 2)
                assertEquals(null, getUpdateJob(service))

                MeshServiceHolder.attach(bluetooth)
                service.onStartCommand(Intent(MeshForegroundService.ACTION_START), 0, 3)
                val restartedJob = getUpdateJob(service)
                assertTrue("Peer-count observer must restart on ACTION_START after ACTION_STOP", restartedJob?.isActive == true)
            } finally {
                service.onDestroy()
            }
        }
    }

    @Test
    fun `ACTION_START arriving during ACTION_QUIT promotes foreground and requests reopenAfterShutdown`() {
        val blocker = CompletableDeferred<Unit>()
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val coordinator = spy(
            AppShutdownCoordinator(
                relayManager = Lazy { mock<NostrRelayManager>() },
                powerManager = Lazy { mock<PowerManager>() },
                restarter = Lazy { ProcessRestarter {} },
                stopTor = { blocker.await() },
                awaitConversations = { blocker.await() },
                clearAppState = {},
                scope = scope,
                killProcess = {}
            )
        )
        val service = createService().apply {
            shutdownCoordinatorOverride = coordinator
        }

        mockConstruction(PeerAvailabilityNotifier::class.java).use {
            service.onCreate()
            try {
                assertEquals(
                    Service.START_NOT_STICKY,
                    service.onStartCommand(Intent(MeshForegroundService.ACTION_QUIT), 0, 1)
                )
                assertEquals(
                    Service.START_NOT_STICKY,
                    service.onStartCommand(Intent(MeshForegroundService.ACTION_START), 0, 2)
                )
                verify(coordinator).reopenAfterShutdown()
            } finally {
                blocker.cancel()
                service.onDestroy()
            }
        }
    }

    @Test
    fun `fresh service instance receiving ACTION_START during singleton shutdown refuses to start mesh`() {
        val blocker = CompletableDeferred<Unit>()
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val coordinator = spy(
            AppShutdownCoordinator(
                relayManager = Lazy { mock<NostrRelayManager>() },
                powerManager = Lazy { mock<PowerManager>() },
                restarter = Lazy { ProcessRestarter {} },
                stopTor = { blocker.await() },
                awaitConversations = { blocker.await() },
                clearAppState = {},
                scope = scope,
                killProcess = {}
            )
        )
        val firstService = createService().apply { shutdownCoordinatorOverride = coordinator }
        val recreatedService = createService().apply { shutdownCoordinatorOverride = coordinator }

        mockConstruction(PeerAvailabilityNotifier::class.java).use {
            firstService.onCreate()
            recreatedService.onCreate()
            try {
                firstService.onStartCommand(Intent(MeshForegroundService.ACTION_QUIT), 0, 1)
                assertTrue(coordinator.isShuttingDown)

                val result = recreatedService.onStartCommand(Intent(MeshForegroundService.ACTION_START), 0, 2)
                assertEquals(Service.START_NOT_STICKY, result)
                verify(coordinator).reopenAfterShutdown()
                assertEquals(null, MeshServiceHolder.meshService)
            } finally {
                blocker.cancel()
                firstService.onDestroy()
                recreatedService.onDestroy()
            }
        }
    }

    @Test
    fun `service refuses to start or initialize mesh when StartupWipe is incomplete on launch`() {
        PanicMarker.markPending(context)
        StartupWipe.finishPendingWipe(context) {
            WipeResult(confirmed = false, leftoverPaths = listOf("databases/bitchat_conversations.db"))
        }
        assertTrue(StartupWipe.isIncompleteOnLaunch)

        org.junit.Assert.assertFalse(
            "MeshForegroundService.start must refuse when wipe is incomplete",
            MeshForegroundService.start(context)
        )

        val service = createService()
        service.onCreate()
        try {
            val result = service.onStartCommand(Intent(MeshForegroundService.ACTION_START), 0, 1)
            assertEquals(Service.START_NOT_STICKY, result)
            assertEquals(null, getUpdateJob(service))
            assertEquals(null, MeshServiceHolder.meshService)
            assertEquals(null, MeshServiceHolder.unifiedMeshService)
        } finally {
            service.onDestroy()
        }
    }

    private fun createService(): MeshForegroundService {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN
        )
        return spy(Robolectric.buildService(MeshForegroundService::class.java).get()).apply {
            doReturn("Bitchat").whenever(this).getString(R.string.app_name)
            doReturn("Mesh").whenever(this).getString(R.string.mesh_service_channel_name)
            doReturn("Mesh service").whenever(this).getString(R.string.mesh_service_channel_desc)
            doReturn("Mesh running").whenever(this).getString(R.string.mesh_service_notification_content, 0)
            doReturn("Quit").whenever(this).getString(R.string.notification_action_quit_bitchat)
            doNothing().whenever(this).startForeground(any(), any(), any())
            doNothing().whenever(this).startForeground(any(), any())
        }
    }

    private fun getUpdateJob(service: MeshForegroundService): Job? {
        val field = MeshForegroundService::class.java.getDeclaredField("updateJob")
        field.isAccessible = true
        return field.get(service) as? Job
    }
}
