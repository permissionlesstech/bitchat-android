package com.bitchat.android.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.Service
import android.content.Intent
import com.bitchat.android.groups.CrewSharingNotificationState
import com.bitchat.android.groups.CrewSharingSnapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.spy
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MeshForegroundServiceCrewSharingTest {

    @After
    fun tearDown() {
        CrewSharingNotificationState.clear()
    }

    @Test
    fun `persistent notification reflects active crew live sharing, redacts lockscreen, and offers stop action`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN
        )
        val service = createServiceWithShippedStrings()

        val idle = service.buildNotification(activePeers = 2, sharing = CrewSharingSnapshot())
        assertEquals("Mesh running — 2 peers", idle.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(1, idle.actions?.size)
        assertEquals("Quit bitchat", idle.actions?.get(0)?.title)

        val single = service.buildNotification(
            activePeers = 2,
            sharing = CrewSharingSnapshot(activeCount = 1, groupNames = listOf("Trail Crew"))
        )
        assertEquals(
            "Mesh running — 2 peers · Sharing live location with Trail Crew",
            single.extras.getString(Notification.EXTRA_TEXT)
        )
        assertEquals(Notification.VISIBILITY_PRIVATE, single.visibility)
        assertNotNull(single.publicVersion)
        assertEquals(
            "Mesh running — 2 peers",
            single.publicVersion.extras.getString(Notification.EXTRA_TEXT)
        )
        assertTrue(single.publicVersion.actions.isNullOrEmpty())
        assertEquals(2, single.actions?.size)
        assertEquals("Stop sharing", single.actions?.get(0)?.title)
        assertEquals("Quit bitchat", single.actions?.get(1)?.title)

        val unnamedFallback = service.buildNotification(
            activePeers = 2,
            sharing = CrewSharingSnapshot(activeCount = 1, groupNames = emptyList())
        )
        assertEquals(
            "Mesh running — 2 peers · Sharing live location",
            unnamedFallback.extras.getString(Notification.EXTRA_TEXT)
        )
        assertEquals(2, unnamedFallback.actions?.size)

        val multi = service.buildNotification(
            activePeers = 4,
            sharing = CrewSharingSnapshot(activeCount = 2, groupNames = listOf("Basecamp", "Trail Crew"))
        )
        assertEquals(
            "Mesh running — 4 peers · Sharing live location with 2 groups",
            multi.extras.getString(Notification.EXTRA_TEXT)
        )
        assertEquals(2, multi.actions?.size)
    }

    @Test
    fun `without Bluetooth access the notification speaks of the share alone, and not on the lock screen`() {
        val service = createServiceWithShippedStrings()
        doReturn("Sharing live location with Trail Crew").`when`(service).getString(
            com.bitchat.android.R.string.crew_service_notification_sharing_one,
            "Trail Crew"
        )
        val notification = service.buildNotification(
            activePeers = 2,
            sharing = CrewSharingSnapshot(activeCount = 1, groupNames = listOf("Trail Crew"))
        )
        assertEquals(
            "Sharing live location with Trail Crew",
            notification.extras.getString(Notification.EXTRA_TEXT)
        )
        assertNull(notification.publicVersion.extras.getString(Notification.EXTRA_TEXT))
    }

    @Test
    fun `crew sharing state sorts group names deterministically`() {
        CrewSharingNotificationState.update(activeCount = 2, groupNames = listOf("Trail Crew", "Basecamp"))
        assertEquals(
            CrewSharingSnapshot(activeCount = 2, groupNames = listOf("Basecamp", "Trail Crew")),
            CrewSharingNotificationState.snapshot.value
        )
    }

    @Test
    fun `stop crew sharing service action clears active sharing state and stops if not foregrounded`() {
        val service = createServiceWithShippedStrings()
        CrewSharingNotificationState.update(listOf("Trail Crew"))
        assertTrue(CrewSharingNotificationState.snapshot.value.isSharing)

        val startMode = service.onStartCommand(
            Intent(service, MeshForegroundService::class.java).apply {
                action = MeshForegroundService.ACTION_STOP_CREW_SHARING
            },
            0,
            1
        )

        assertFalse(CrewSharingNotificationState.snapshot.value.isSharing)
        assertEquals(Service.START_NOT_STICKY, startMode)
    }

    private fun createServiceWithShippedStrings(): MeshForegroundService {
        val service = spy(Robolectric.buildService(MeshForegroundService::class.java).get())
        doReturn("bitchat").`when`(service).getString(com.bitchat.android.R.string.app_name)
        doReturn("Quit bitchat")
            .`when`(service)
            .getString(com.bitchat.android.R.string.notification_action_quit_bitchat)
        doReturn("Stop sharing")
            .`when`(service)
            .getString(com.bitchat.android.R.string.notification_action_stop_sharing)
        doReturn("Mesh running — 2 peers")
            .`when`(service)
            .getString(com.bitchat.android.R.string.mesh_service_notification_content, 2)
        doReturn("Mesh running — 4 peers")
            .`when`(service)
            .getString(com.bitchat.android.R.string.mesh_service_notification_content, 4)
        doReturn("Mesh running — 2 peers · Sharing live location with Trail Crew")
            .`when`(service)
            .getString(
                com.bitchat.android.R.string.mesh_service_notification_sharing_one,
                2,
                "Trail Crew"
            )
        doReturn("Mesh running — 2 peers · Sharing live location")
            .`when`(service)
            .getString(
                com.bitchat.android.R.string.mesh_service_notification_sharing_generic,
                2
            )
        doReturn("Mesh running — 4 peers · Sharing live location with 2 groups")
            .`when`(service)
            .getString(
                com.bitchat.android.R.string.mesh_service_notification_sharing_many,
                4,
                2
            )
        return service
    }
}
