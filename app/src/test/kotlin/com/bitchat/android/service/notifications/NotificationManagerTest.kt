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
    private val dmPeerID = "0123456789abcdef"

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
        NotificationFocusState.currentGeohash = null
        NotificationFocusState.isPlaceFeedVisible = false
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
    fun `group invite notification shows clean title without emojis, redacts lockscreen, opens group, and clears`() {
        val notice = resolveShippedString(R.string.group_joined, "Trail Crew", "alice")

        manager.showGroupInviteNotification(groupPeerID, "Trail Crew", notice)

        val id = NotificationManager.groupInviteNotificationId(groupPeerID)
        val notification = shadowOf(systemManager).getNotification(id)
        assertNotNull(notification)
        assertEquals("Added to Trail Crew", notification.extras.getString(Notification.EXTRA_TITLE))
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
    fun `group removal and admin role notifications format cleanly, redact lockscreen, and clear`() {
        manager.showGroupRemovedNotification(groupPeerID, "Trail Crew")
        val removedId = NotificationManager.groupRemovedNotificationId(groupPeerID)
        val removed = shadowOf(systemManager).getNotification(removedId)
        assertNotNull(removed)
        assertEquals("Removed from Trail Crew", removed.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("You were removed from #Trail Crew", removed.extras.getString(Notification.EXTRA_TEXT))
        assertEquals("Group update", removed.publicVersion.extras.getString(Notification.EXTRA_TITLE))

        manager.showGroupAdminChangedNotification(groupPeerID, "Trail Crew", isNowAdmin = true)
        val adminId = NotificationManager.groupAdminNotificationId(groupPeerID)
        val promoted = shadowOf(systemManager).getNotification(adminId)
        assertNotNull(promoted)
        assertEquals("Admin in Trail Crew", promoted.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("You are now a group admin", promoted.extras.getString(Notification.EXTRA_TEXT))

        manager.showGroupAdminChangedNotification(groupPeerID, "Trail Crew", isNowAdmin = false)
        val demoted = shadowOf(systemManager).getNotification(adminId)
        assertNotNull(demoted)
        assertEquals("Admin change in Trail Crew", demoted.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("You are no longer a group admin", demoted.extras.getString(Notification.EXTRA_TEXT))

        manager.clearNotificationsForSender(groupPeerID)
        assertNull(shadowOf(systemManager).getNotification(adminId))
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
            "alice sent SOS · Trail Crew",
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
        assertEquals("alice needs help · Trail Crew", urgent.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("bob · Trail Crew", routine.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("At meetup", routine.extras.getString(Notification.EXTRA_TEXT))
        assertEquals("Crew check-in", routine.publicVersion.extras.getString(Notification.EXTRA_TITLE))

        val launchIntent = shadowOf(routine.contentIntent).savedIntent
        assertTrue(launchIntent.getBooleanExtra(NotificationManager.EXTRA_OPEN_PRIVATE_CHAT, false))
        assertTrue(launchIntent.getBooleanExtra(NotificationManager.EXTRA_OPEN_CREW_RADAR, false))
        assertEquals(groupPeerID, launchIntent.getStringExtra(NotificationManager.EXTRA_PEER_ID))

        NotificationManager.acknowledgeConversation(application, groupPeerID)
        assertNull(shadowOf(systemManager).getNotification(urgentId))
        assertNull(shadowOf(systemManager).getNotification(routineId))
    }

    @Test
    fun `favorite notification shows mutual and one-way guidance, opens DM, and clears`() {
        manager.showFavoriteNotification(dmPeerID, "alice", isMutual = false)
        val favId = NotificationManager.favoriteNotificationId(dmPeerID)
        val oneWay = shadowOf(systemManager).getNotification(favId)
        assertNotNull(oneWay)
        assertEquals("alice favorited you", oneWay.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(
            "Favorite back to keep messaging over Nostr",
            oneWay.extras.getString(Notification.EXTRA_TEXT)
        )
        assertEquals("New favorite", oneWay.publicVersion.extras.getString(Notification.EXTRA_TITLE))

        manager.showFavoriteNotification(dmPeerID, "alice", isMutual = true)
        val mutual = shadowOf(systemManager).getNotification(favId)
        assertNotNull(mutual)
        assertEquals(
            "Mutual favorite — you can message over Nostr",
            mutual.extras.getString(Notification.EXTRA_TEXT)
        )

        val launchIntent = shadowOf(mutual.contentIntent).savedIntent
        assertTrue(launchIntent.getBooleanExtra(NotificationManager.EXTRA_OPEN_PRIVATE_CHAT, false))
        assertEquals(dmPeerID, launchIntent.getStringExtra(NotificationManager.EXTRA_PEER_ID))

        manager.clearNotificationsForSender(dmPeerID)
        assertNull(shadowOf(systemManager).getNotification(favId))
    }

    @Test
    fun `place feed notifications suppress when Place Feed is focused in foreground and show when unfocused`() {
        assertNotNull(
            systemManager.getNotificationChannel(NotificationManager.PLACE_FEED_CHANNEL_ID)
        )

        manager.setAppBackgroundState(false)
        manager.setPlaceFeedVisible(true)
        manager.showPlaceFeedNotification(
            placeLabel = "Downtown",
            senderNickname = "alice",
            body = "See you there",
            isReaction = false
        )
        assertNull(shadowOf(systemManager).getNotification(NotificationManager.PLACE_FEED_NOTIFICATION_ID))

        manager.setPlaceFeedVisible(false)
        manager.showPlaceFeedNotification(
            placeLabel = "Downtown",
            senderNickname = "alice",
            body = "See you there",
            isReaction = false
        )
        val replyNotif = shadowOf(systemManager).getNotification(NotificationManager.PLACE_FEED_NOTIFICATION_ID)
        assertNotNull(replyNotif)
        assertEquals(NotificationManager.PLACE_FEED_CHANNEL_ID, replyNotif.channelId)
        assertEquals("Reply in Downtown", replyNotif.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("alice: See you there", replyNotif.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(
            "Place Feed activity",
            replyNotif.publicVersion.extras.getString(Notification.EXTRA_TITLE)
        )
        val launchIntent = shadowOf(replyNotif.contentIntent).savedIntent
        assertTrue(launchIntent.getBooleanExtra(NotificationManager.EXTRA_OPEN_PLACE_FEED, false))

        // Backgrounded with Place Feed still on top still notifies.
        manager.setPlaceFeedVisible(true)
        manager.setAppBackgroundState(true)
        manager.showPlaceFeedNotification(
            placeLabel = "Downtown",
            senderNickname = "bob",
            body = "Original post",
            isReaction = true,
            reactionText = "+"
        )
        val reactionNotif = shadowOf(systemManager).getNotification(NotificationManager.PLACE_FEED_NOTIFICATION_ID)
        assertNotNull(reactionNotif)
        assertEquals("Reaction in Downtown", reactionNotif.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("bob reacted + to your post", reactionNotif.extras.getString(Notification.EXTRA_TEXT))

        manager.clearPlaceFeedNotifications()
        assertNull(shadowOf(systemManager).getNotification(NotificationManager.PLACE_FEED_NOTIFICATION_ID))
    }

    @Test
    fun `mesh and geohash reply notifications use clean reply titles without emojis`() {
        manager.showMeshMentionNotification(
            senderNickname = "alice",
            messageContent = "> @bob: are we meeting?\nyes, five minutes",
            senderPeerID = dmPeerID,
            isReply = true
        )
        val meshNotif = shadowOf(systemManager).getNotification(4000)
        assertNotNull(meshNotif)
        assertEquals("Reply in Mesh Chat", meshNotif.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("alice: yes, five minutes", meshNotif.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(Notification.VISIBILITY_PRIVATE, meshNotif.visibility)
        assertEquals(
            "Mesh chat activity",
            meshNotif.publicVersion.extras.getString(Notification.EXTRA_TITLE)
        )

        manager.showGeohashNotification(
            geohash = "u4pru",
            senderNickname = "alice#1234",
            messageContent = "> @bob#abcd: heading out\non my way",
            isReply = true
        )
        val geoNotif = shadowOf(systemManager).getNotification(3000 + "u4pru".hashCode())
        assertNotNull(geoNotif)
        assertEquals("Reply in #u4pru", geoNotif.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("alice#1234: on my way", geoNotif.extras.getString(Notification.EXTRA_TEXT))

        // Second reply in same geohash uses replies title (not mentions)
        manager.showGeohashNotification(
            geohash = "u4pru",
            senderNickname = "carol#5678",
            messageContent = "> @bob#abcd: heading out\nme too",
            isReply = true
        )
        val multiReplyGeoNotif = shadowOf(systemManager).getNotification(3000 + "u4pru".hashCode())
        assertEquals("2 replies in #u4pru", multiReplyGeoNotif.extras.getString(Notification.EXTRA_TITLE))

        // Reply in a second geohash produces a redacted summary that counts replies
        manager.showGeohashNotification(
            geohash = "9q8yy",
            senderNickname = "dave#9999",
            messageContent = "> @bob#abcd: ping\nack",
            isReply = true
        )
        val geoSummary = shadowOf(systemManager).getNotification(998)
        assertNotNull(geoSummary)
        assertEquals(Notification.VISIBILITY_PRIVATE, geoSummary.visibility)
        assertNotNull(geoSummary.publicVersion)
        assertEquals("bitchat - 3 replies", geoSummary.extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun `channel notification matcher distinguishes quoted replies, mentions, geohash suffixes, and word boundaries`() {
        assertEquals(
            ChannelAttention.REPLY,
            ChannelNotificationMatcher.classify("> @alice: hello\nsee you soon", "alice")
        )
        assertEquals(
            ChannelAttention.REPLY,
            ChannelNotificationMatcher.classify("> @alice#1a2b: hello\nsee you soon", "alice", "1a2b")
        )
        assertEquals(
            ChannelAttention.NONE,
            ChannelNotificationMatcher.classify("> @alice#9999: hello\nsee you soon", "alice", "1a2b")
        )
        assertEquals(
            ChannelAttention.MENTION,
            ChannelNotificationMatcher.classify("> @carol: hi\nping @alice#1a2b", "alice", "1a2b")
        )
        assertEquals(
            ChannelAttention.MENTION,
            ChannelNotificationMatcher.classify("hey (@alice)!", "alice")
        )
        assertEquals(
            ChannelAttention.NONE,
            ChannelNotificationMatcher.classify("ping @alice#9999", "alice", "1a2b")
        )
        assertEquals(
            ChannelAttention.NONE,
            ChannelNotificationMatcher.classify("contact bob@alice.com for details", "alice")
        )
        assertEquals(
            ChannelAttention.NONE,
            ChannelNotificationMatcher.classify("paging @alice-2", "alice")
        )
    }

    @Test
    fun `clearing notifications on UI manager clears pending history on background manager instances`() {
        val backgroundManager = NotificationManager(
            context = application,
            notificationManager = NotificationManagerCompat.from(application),
            isConversationMuted = { it in mutedConversations },
            resolveString = { resId, args -> resolveShippedString(resId, *args) }
        )
        backgroundManager.setAppBackgroundState(true)

        backgroundManager.showGeohashNotification(
            geohash = "u4pru",
            senderNickname = "alice#1234",
            messageContent = "first mention @bob",
            isMention = true
        )
        assertEquals(1, backgroundManager.getPendingNotificationCount())

        // UI manager clears the geohash when opened.
        manager.clearNotificationsForGeohash("u4pru")
        assertEquals(0, backgroundManager.getPendingNotificationCount())

        // Next geohash reply must start fresh (count = 1, singular reply title) instead of resurrecting old history.
        backgroundManager.showGeohashNotification(
            geohash = "u4pru",
            senderNickname = "carol#5678",
            messageContent = "> @bob: ping\nhi",
            isReply = true
        )
        val geoNotif = shadowOf(systemManager).getNotification(3000 + "u4pru".hashCode())
        assertEquals("Reply in #u4pru", geoNotif.extras.getString(Notification.EXTRA_TITLE))

        // Panic/global clear resets every live manager and focus snapshot.
        NotificationFocusState.currentGeohash = "u4pru"
        NotificationFocusState.isPlaceFeedVisible = true
        NotificationManager.clearAllLiveManagers(application)
        assertEquals(0, backgroundManager.getPendingNotificationCount())
        assertNull(NotificationFocusState.currentGeohash)
        assertFalse(NotificationFocusState.isPlaceFeedVisible)
    }

    @Test
    fun `re-inviting to a group cancels any lingering removal notification`() {
        manager.showGroupRemovedNotification(groupPeerID, "Trail Crew")
        val removedId = NotificationManager.groupRemovedNotificationId(groupPeerID)
        assertNotNull(shadowOf(systemManager).getNotification(removedId))

        manager.showGroupInviteNotification(groupPeerID, "Trail Crew", "you joined #Trail Crew, invited by alice")
        assertNull(shadowOf(systemManager).getNotification(removedId))
        assertNotNull(shadowOf(systemManager).getNotification(NotificationManager.groupInviteNotificationId(groupPeerID)))
    }

    @Test
    fun `geohash and mesh notifications still fire when overlaid by DM or Place Feed`() {
        manager.setAppBackgroundState(false)
        manager.setCurrentGeohash("u4pru")
        manager.setCurrentPrivateChatPeer(dmPeerID)

        manager.showGeohashNotification(
            geohash = "u4pru",
            senderNickname = "alice#1234",
            messageContent = "hey @bob",
            isMention = true
        )
        assertNotNull(shadowOf(systemManager).getNotification(3000 + "u4pru".hashCode()))

        manager.clearNotificationsForGeohash("u4pru")
        manager.setCurrentPrivateChatPeer(null)
        manager.setCurrentGeohash(null)
        manager.setPlaceFeedVisible(true)

        manager.showMeshMentionNotification(
            senderNickname = "alice",
            messageContent = "hey @bob",
            senderPeerID = dmPeerID
        )
        assertNotNull(shadowOf(systemManager).getNotification(4000))
    }

    @Test
    fun `background mesh helper notifies public replies and mentions while blocking muted panic and blocked senders`() {
        val replyMsg = com.bitchat.android.model.BitchatMessage(
            sender = "alice",
            content = "> @bob: are you nearby?\nyes, right here",
            timestamp = java.util.Date(),
            isRelay = false,
            isPrivate = false,
            senderPeerID = dmPeerID
        )

        // Panic suspended -> suppressed
        MeshBackgroundNotificationHelper.notifyPublicMeshAttentionIfNeeded(
            context = application,
            message = replyMsg,
            myPeerID = "fedcba9876543210",
            notificationManager = manager,
            isPanicSuspended = { true },
            isFingerprintBlocked = { false },
            currentNicknameProvider = { "bob" }
        )
        assertNull(shadowOf(systemManager).getNotification(4000))

        // Blocked sender -> suppressed
        MeshBackgroundNotificationHelper.notifyPublicMeshAttentionIfNeeded(
            context = application,
            message = replyMsg,
            myPeerID = "fedcba9876543210",
            notificationManager = manager,
            peerFingerprintLookup = { "fp_blocked" },
            isPanicSuspended = { false },
            isFingerprintBlocked = { it == "fp_blocked" },
            currentNicknameProvider = { "bob" }
        )
        assertNull(shadowOf(systemManager).getNotification(4000))

        // Allowed background public mesh reply -> notifies
        MeshBackgroundNotificationHelper.notifyPublicMeshAttentionIfNeeded(
            context = application,
            message = replyMsg,
            myPeerID = "fedcba9876543210",
            notificationManager = manager,
            peerNicknameLookup = { "alice" },
            peerFingerprintLookup = { "fp_ok" },
            isPanicSuspended = { false },
            isFingerprintBlocked = { false },
            currentNicknameProvider = { "bob" }
        )
        val meshNotif = shadowOf(systemManager).getNotification(4000)
        assertNotNull(meshNotif)
        assertEquals("Reply in Mesh Chat", meshNotif.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("alice: yes, right here", meshNotif.extras.getString(Notification.EXTRA_TEXT))

        // Blocked / panic-suspended mesh favorite -> suppressed
        val favId = NotificationManager.favoriteNotificationId(dmPeerID)
        MeshBackgroundNotificationHelper.notifyFavoriteIfAllowed(
            context = application,
            conversationID = dmPeerID,
            senderNickname = "alice",
            isMutual = true,
            notificationManager = manager,
            peerFingerprintLookup = { "fp_blocked" },
            isPanicSuspended = { false },
            isFingerprintBlocked = { it == "fp_blocked" }
        )
        assertNull(shadowOf(systemManager).getNotification(favId))

        MeshBackgroundNotificationHelper.notifyFavoriteIfAllowed(
            context = application,
            conversationID = dmPeerID,
            senderNickname = "alice",
            isMutual = true,
            notificationManager = manager,
            peerFingerprintLookup = { "fp_ok" },
            isPanicSuspended = { true },
            isFingerprintBlocked = { false }
        )
        assertNull(shadowOf(systemManager).getNotification(favId))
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
