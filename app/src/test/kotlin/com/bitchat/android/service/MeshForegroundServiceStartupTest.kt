package com.bitchat.android.service

import android.Manifest
import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import com.bitchat.android.groups.crew.CrewSharingNotificationState
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.UnifiedMeshService
import com.bitchat.android.R
import androidx.core.app.NotificationManagerCompat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.mockito.Mockito.mockConstruction
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 34], application = Application::class)
class MeshForegroundServiceStartupTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        MeshServicePreferences.init(context)
        MeshServicePreferences.setBackgroundEnabled(true)
        MeshServiceHolder.clear()
    }

    @After
    fun tearDown() {
        MeshServiceHolder.clear()
        CrewSharingNotificationState.clear()
    }

    @Test
    fun `background start rejection is deferred instead of crashing caller`() {
        val caller = mock<Context>()
        whenever(caller.checkPermission(any(), any(), any())).thenReturn(PackageManager.PERMISSION_GRANTED)
        whenever(caller.startForegroundService(any())).thenThrow(
            ForegroundServiceStartNotAllowedException("synthetic background denial"))
        assertFalse(MeshForegroundService.start(caller))
        verify(caller).startForegroundService(any())
        verify(caller, never()).startService(any())
    }

    @Test
    fun `foreground promotion rejection is contained`() {
        val service = attachedService()
        denyPromotion(service, ForegroundServiceStartNotAllowedException("synthetic promotion denial"))
        assertFalse(promote(service))
    }

    @Test
    fun `permission revocation during promotion is contained`() {
        val service = attachedService()
        denyPromotion(service, SecurityException("synthetic permission revocation"))
        assertFalse(promote(service))
    }

    @Test
    fun `promotion happens before mesh startup`() {
        val events = mutableListOf<String>()
        val bluetooth = mock<BluetoothMeshService> { on { isReusable() } doReturn true }
        val unified = mock<UnifiedMeshService>()
        MeshServiceHolder.attach(bluetooth)
        MeshServiceHolder::class.java.getDeclaredField("unifiedMeshService").apply {
            isAccessible = true
            set(null, unified)
        }
        doAnswer { events.add("mesh"); null }.whenever(unified).startServices()
        val service = attachedService()
        doAnswer { events.add("foreground"); null }.whenever(service).startForeground(any(), any(), any())
        doAnswer { events.add("foreground"); null }.whenever(service).startForeground(any(), any())
        service.onStartCommand(Intent(context, MeshForegroundService::class.java).apply {
            action = MeshForegroundService.ACTION_START
        }, 0, 1)
        assertEquals(listOf("foreground", "mesh"), events)
    }

    @Test
    fun `denied promotion stops without mesh startup or sticky retry`() {
        val bluetooth = mock<BluetoothMeshService> { on { isReusable() } doReturn true }
        MeshServiceHolder.attach(bluetooth)
        val service = attachedService()
        denyPromotion(service, ForegroundServiceStartNotAllowedException("synthetic promotion denial"))
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 7))
        verify(service).stopSelf(7)
        verify(bluetooth, never()).startServices()
        verify(bluetooth, never()).isReusable()
    }

    @Test
    fun `accepted foreground launch promotes before stopping after background mesh is disabled`() {
        val service = attachedService()
        stubNotificationCleanup(service)
        val events = mutableListOf<String>()
        doAnswer { events.add("promote"); null }.whenever(service).startForeground(any(), any(), any())
        doAnswer { events.add("promote"); null }.whenever(service).startForeground(any(), any())
        doAnswer { events.add("stop"); null }.whenever(service).stopSelf(8)

        assertEquals(true, MeshForegroundService.start(context))
        val request = shadowOf(RuntimeEnvironment.getApplication()).nextStartedService
        MeshServicePreferences.setBackgroundEnabled(false)

        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(request, 0, 8))
        assertEquals(listOf("promote", "stop"), events)
        assertEquals(null, MeshServiceHolder.meshService)
    }

    @Test
    fun `revoked permissions before dispatch stop without starting transports`() {
        val service = attachedService()
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        stubNotificationCleanup(service)
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 9))
        verify(service).stopSelf(9)
        verify(service, never()).startForeground(any(), any(), any())
        verify(service, never()).startForeground(any(), any())
        assertEquals(null, MeshServiceHolder.meshService)
    }

    @Test
    fun `location is a service type only while a crew share runs`() {
        fun types(mesh: Boolean, location: Boolean, sharing: Boolean, legacyScan: Boolean = false) =
            foregroundServiceTypes(mesh, location, sharing, scanNeedsLocation = legacyScan)
        val connected = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val location = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION

        assertEquals(connected, types(mesh = true, location = true, sharing = false))
        assertEquals(connected or location, types(mesh = true, location = true, sharing = true))
        assertEquals(location, types(mesh = false, location = true, sharing = true))
        assertEquals(connected, types(mesh = true, location = false, sharing = true))
        // Android 11 and older find peers in the background only with it.
        assertEquals(
            connected or location,
            types(mesh = true, location = true, sharing = false, legacyScan = true)
        )
    }

    @Test
    fun `without Bluetooth access the service runs only while a crew share does`() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertFalse(MeshForegroundService.start(context))

        CrewSharingNotificationState.update(listOf("Trail Crew"))
        assertTrue(MeshForegroundService.start(context))
        // Nothing else can arrive, so this is not what notifications may be offered for.
        assertFalse(MeshForegroundService.hasMeshLease(context))

        CrewSharingNotificationState.clear()
        assertFalse(MeshForegroundService.start(context))
    }

    @Test
    fun `with background running off the service runs for a crew share, without the mesh`() {
        val service = attachedService()
        MeshServicePreferences.setBackgroundEnabled(false)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertFalse(MeshForegroundService.start(context))
        stubNotificationCleanup(service)
        doReturn("Live").whenever(service).getString(R.string.crew_service_notification_redacted)
        doReturn("Sharing").whenever(service)
            .getString(R.string.crew_service_notification_sharing_one, "Trail Crew")
        doReturn("Stop sharing").whenever(service).getString(R.string.notification_action_stop_sharing)

        CrewSharingNotificationState.update(listOf("Trail Crew"))
        assertTrue(MeshForegroundService.start(context))
        val start = Intent(context, MeshForegroundService::class.java)
            .setAction(MeshForegroundService.ACTION_START)
        assertEquals(Service.START_STICKY, service.onStartCommand(start, 0, 1))
        verify(service, atLeastOnce())
            .startForeground(any(), any(), eq(ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION))
        assertEquals(null, MeshServiceHolder.meshService)
    }

    @Test
    fun `without Bluetooth access the service ends with the share`() {
        val service = attachedService()
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        stubNotificationCleanup(service)
        doReturn("Live").whenever(service).getString(R.string.crew_service_notification_redacted)
        doReturn("Sharing").whenever(service)
            .getString(R.string.crew_service_notification_sharing_one, "Trail Crew")
        doReturn("Stop sharing").whenever(service).getString(R.string.notification_action_stop_sharing)
        CrewSharingNotificationState.update(listOf("Trail Crew"))
        val start = Intent(context, MeshForegroundService::class.java)
            .setAction(MeshForegroundService.ACTION_START)
        assertEquals(Service.START_STICKY, service.onStartCommand(start, 0, 1))
        verify(service, atLeastOnce())
            .startForeground(any(), any(), eq(ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION))

        val stop = Intent(context, MeshForegroundService::class.java)
            .setAction(MeshForegroundService.ACTION_STOP_CREW_SHARING)
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(stop, 0, 2))
        verify(service, atLeastOnce()).stopSelf()
    }

    @Test
    fun `onCreate does not initialize mesh before promotion`() {
        val bluetooth = mock<BluetoothMeshService> { on { isReusable() } doReturn true }
        MeshServiceHolder.attach(bluetooth)
        val service = attachedService()
        doReturn("Mesh").whenever(service).getString(R.string.mesh_service_channel_name)
        doReturn("Mesh service").whenever(service).getString(R.string.mesh_service_channel_desc)
        mockConstruction(PeerAvailabilityNotifier::class.java).use {
            try {
                service.onCreate()
                verifyNoInteractions(bluetooth)
            } finally {
                service.onDestroy()
            }
        }
    }

    private fun attachedService(): MeshForegroundService {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN)
        return spy(Robolectric.buildService(MeshForegroundService::class.java).get()).apply {
            doReturn("Bitchat").whenever(this).getString(R.string.app_name)
            doReturn("Mesh running").whenever(this).getString(R.string.mesh_service_notification_content, 0)
            doReturn("Quit").whenever(this).getString(R.string.notification_action_quit_bitchat)
        }
    }

    private fun stubNotificationCleanup(service: MeshForegroundService) {
        MeshForegroundService::class.java.getDeclaredField("notificationManager").apply {
            isAccessible = true
            set(service, NotificationManagerCompat.from(context))
        }
        MeshForegroundService::class.java.getDeclaredField("peerAvailabilityNotifier").apply {
            isAccessible = true
            set(service, mock<PeerAvailabilityNotifier>())
        }
    }

    private fun promote(service: MeshForegroundService): Boolean =
        MeshForegroundService::class.java.getDeclaredMethod("startForegroundCompat", Notification::class.java)
            .apply { isAccessible = true }
            .invoke(service, Notification.Builder(context, "synthetic").build()) as Boolean

    private fun denyPromotion(service: MeshForegroundService, error: RuntimeException) {
        doThrow(error).whenever(service).startForeground(any(), any(), any())
        doThrow(error).whenever(service).startForeground(any(), any())
    }
}
