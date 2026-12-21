package com.bitchat.android.service.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager as AndroidNotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.R
import com.bitchat.android.groups.CrewCheckInPayload
import com.bitchat.android.groups.CrewCheckInStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NotificationManagerTest {

    private lateinit var application: Application
    private lateinit var systemManager: AndroidNotificationManager
    private lateinit var manager: NotificationManager
    private val mutedConversations = mutableSetOf<String>()

    private val groupPeerID = "group_0123456789abcdef0123456789abcdef"

    /**
     * JVM unit tests do not package merged Android resources, so load the shipped default catalog
     * directly to verify the exact strings that ship in `values/strings.xml`.
     */
    private val shippedStrings: Map<String, String> by lazy {
        val xml = File("src/main/res/values/strings.xml").readText()
        Regex("""<string name="([^"]+)"[^>]*>(.*?)</string>""")
            .findAll(xml)
            .associate { match ->
                match.groupValues[1] to match.groupValues[2]
                    .replace("\\'", "'")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                    .replace("&amp;", "&")
            }
    }

    private val resIdToName: Map<Int, String> by lazy {
        R.string::class.java.fields
            .filter { it.type == Int::class.javaPrimitiveType }
            .associate { it.getInt(null) to it.name }
    }

    private fun resolveShippedString(resId: Int, vararg args: Any): String {
        val name = requireNotNull(resIdToName[resId]) { "Unknown string resource ID: $resId" }
        val template = requireNotNull(shippedStrings[name]) { "Missing string in values/strings.xml: $name" }
        return if (args.isEmpty()) template else String.format(Locale.US, template, *args)
    }

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        systemManager =
            application.getSystemService(Context.NOTIFICATION_SERVICE) as AndroidNotificationManager
        systemManager.cancelAll()
        mutedConversations.clear()
        manager = NotificationManager(
            context = application,
            notificationManager = NotificationManagerCompat.from(application),
            isConversationMuted = { it in mutedConversations },
            resolveString = { resId, args -> resolveShippedString(resId, *args) }
        )
        manager.setAppBackgroundState(true)
        manager.setCurrentPrivateChatPeer(null)
    }

    @Test
    fun `group invite notification shows iOS-style title, redacts lockscreen, opens group, and clears`() {
        val notice = resolveShippedString(R.string.group_joined, "Trail Crew", "alice")

        manager.showGroupInviteNotification(groupPeerID, "Trail Crew", notice)

        val id = NotificationManager.groupInviteNotificationId(groupPeerID)
        val notification = shadowOf(systemManager).getNotification(id)
        assertNotNull(notification)
        assertEquals(
            "👥 Added to Trail Crew",
            notification.extras.getString(Notification.EXTRA_TITLE)
        )
        assertEquals(notice, notification.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        assertNotNull(notification.publicVersion)
        assertEquals(
            "New group invite",
            notification.publicVersion.extras.getString(Notification.EXTRA_TITLE)
        )
        assertEquals(
            "Open bitchat to view it",
            notification.publicVersion.extras.getString(Notification.EXTRA_TEXT)
        )

        val launchIntent = shadowOf(notification.contentIntent).savedIntent
        assertTrue(launchIntent.getBooleanExtra(NotificationManager.EXTRA_OPEN_PRIVATE_CHAT, false))
        assertFalse(launchIntent.getBooleanExtra(NotificationManager.EXTRA_OPEN_CREW_RADAR, false))
        assertEquals(groupPeerID, launchIntent.getStringExtra(NotificationManager.EXTRA_PEER_ID))

        manager.clearNotificationsForSender(groupPeerID)
        assertNull(shadowOf(systemManager).getNotification(id))
    }

    @Test
    fun `muted group suppresses invite and routine check-in, but not urgent SOS`() {
        mutedConversations += groupPeerID

        manager.showGroupInviteNotification(
            groupPeerID,
            "Trail Crew",
            "you joined #Trail Crew, invited by alice"
        )
        manager.showCrewCheckInNotification(
            groupPeerID = groupPeerID,
            groupName = "Trail Crew",
            senderNickname = "alice",
            checkIn = CrewCheckInPayload(CrewCheckInStatus.SAFE, batteryPercent = 80),
            hasLocation = true
        )

        assertNull(
            shadowOf(systemManager).getNotification(
                NotificationManager.groupInviteNotificationId(groupPeerID)
            )
        )
        assertNull(
            shadowOf(systemManager).getNotification(
                NotificationManager.crewCheckInNotificationId(groupPeerID, isUrgent = false)
            )
        )

        manager.showCrewCheckInNotification(
            groupPeerID = groupPeerID,
            groupName = "Trail Crew",
            senderNickname = "alice",
            checkIn = CrewCheckInPayload(CrewCheckInStatus.SOS, batteryPercent = 18),
            hasLocation = true
        )
        val urgentId = NotificationManager.crewCheckInNotificationId(groupPeerID, isUrgent = true)
        val urgent = shadowOf(systemManager).getNotification(urgentId)
        assertNotNull(urgent)
        assertEquals(NotificationManager.CREW_CHECK_IN_CHANNEL_ID, urgent.channelId)
        assertEquals(NotificationCompat.CATEGORY_ALARM, urgent.category)
        assertEquals(
            "🆘 alice sent SOS · Trail Crew",
            urgent.extras.getString(Notification.EXTRA_TITLE)
        )
        assertEquals(
            "SOS · Location shared · 18%",
            urgent.extras.getString(Notification.EXTRA_TEXT)
        )
        assertEquals(
            "Urgent crew check-in",
            urgent.publicVersion.extras.getString(Notification.EXTRA_TITLE)
        )
    }

    @Test
    fun `crew check-in posts on dedicated channel, deep links to Crew Radar, and preserves urgent alerts`() {
        assertNotNull(
            systemManager.getNotificationChannel(NotificationManager.CREW_CHECK_IN_CHANNEL_ID)
        )

        manager.showCrewCheckInNotification(
            groupPeerID = groupPeerID,
            groupName = "Trail Crew",
            senderNickname = "alice",
            checkIn = CrewCheckInPayload(CrewCheckInStatus.NEED_HELP, batteryPercent = 25),
            hasLocation = true
        )
        manager.showCrewCheckInNotification(
            groupPeerID = groupPeerID,
            groupName = "Trail Crew",
            senderNickname = "bob",
            checkIn = CrewCheckInPayload(CrewCheckInStatus.AT_MEETUP, batteryPercent = null),
            hasLocation = false
        )

        val urgentId = NotificationManager.crewCheckInNotificationId(groupPeerID, isUrgent = true)
        val routineId = NotificationManager.crewCheckInNotificationId(groupPeerID, isUrgent = false)
        val urgent = shadowOf(systemManager).getNotification(urgentId)
        val routine = shadowOf(systemManager).getNotification(routineId)
        assertNotNull(urgent)
        assertNotNull(routine)
        assertEquals(
            "⚠️ alice needs help · Trail Crew",
            urgent.extras.getString(Notification.EXTRA_TITLE)
        )
        assertEquals("📍 bob · Trail Crew", routine.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("At meetup", routine.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(
            "Crew check-in",
            routine.publicVersion.extras.getString(Notification.EXTRA_TITLE)
        )

        val launchIntent = shadowOf(routine.contentIntent).savedIntent
        assertTrue(launchIntent.getBooleanExtra(NotificationManager.EXTRA_OPEN_PRIVATE_CHAT, false))
        assertTrue(launchIntent.getBooleanExtra(NotificationManager.EXTRA_OPEN_CREW_RADAR, false))
        assertEquals(groupPeerID, launchIntent.getStringExtra(NotificationManager.EXTRA_PEER_ID))

        NotificationManager.acknowledgeConversation(application, groupPeerID)
        assertNull(shadowOf(systemManager).getNotification(urgentId))
        assertNull(shadowOf(systemManager).getNotification(routineId))
    }

    @Test
    fun `viewing the group in foreground suppresses invite and crew check-in notifications`() {
        manager.setAppBackgroundState(false)
        manager.setCurrentPrivateChatPeer(groupPeerID)

        manager.showGroupInviteNotification(
            groupPeerID,
            "Trail Crew",
            "you joined #Trail Crew, invited by alice"
        )
        manager.showCrewCheckInNotification(
            groupPeerID = groupPeerID,
            groupName = "Trail Crew",
            senderNickname = "alice",
            checkIn = CrewCheckInPayload(CrewCheckInStatus.SOS, batteryPercent = 50),
            hasLocation = true
        )

        assertNull(
            shadowOf(systemManager).getNotification(
                NotificationManager.groupInviteNotificationId(groupPeerID)
            )
        )
        assertNull(
            shadowOf(systemManager).getNotification(
                NotificationManager.crewCheckInNotificationId(groupPeerID, isUrgent = true)
            )
        )
    }
}
