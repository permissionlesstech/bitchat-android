package com.bitchat.android.service.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager as AndroidNotificationManager
import android.content.Context
import android.graphics.Bitmap
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.R
import com.bitchat.android.groups.CrewCheckInPayload
import com.bitchat.android.groups.CrewCheckInStatus
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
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
        NotificationManager.clearAllLiveManagers(application, removeConversationShortcuts = true)
        ContactDirectory.initialize(application) { null }
        systemManager.cancelAll()
        mutedConversations.clear()
        NotificationFocusState.currentGeohash = null
        NotificationFocusState.isPlaceFeedVisible = false
        NotificationFocusState.visibleCrewRadar = null
        manager = NotificationManager(
            context = application,
            notificationManager = NotificationManagerCompat.from(application),
            isConversationMuted = { it in mutedConversations },
            resolveString = { resId, args -> resolveShippedString(resId, *args) },
            resolveShortcutIcon = {
                IconCompat.createWithBitmap(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
            }
        )
        manager.setAppBackgroundState(true)
        manager.setCurrentPrivateChatPeer(null)
    }

    @After
    fun tearDown() {
        NotificationManager.clearAllLiveManagers(application, removeConversationShortcuts = true)
        ContactDirectory.initialize(application) { null }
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
        assertEquals("You were removed from Trail Crew", removed.extras.getString(Notification.EXTRA_TEXT))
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

    private fun checkIn(
        member: String,
        status: CrewCheckInStatus,
        battery: Int? = null,
        hasLocation: Boolean = false,
        group: String = groupPeerID
    ) = manager.showCrewCheckInNotification(
        groupPeerID = group,
        groupName = "Trail Crew",
        senderNickname = member,
        senderFingerprint = "fingerprint-$member",
        checkIn = CrewCheckInPayload(status, batteryPercent = battery),
        hasLocation = hasLocation
    )

    private fun checkInOf(member: String, group: String = groupPeerID): Notification? =
        shadowOf(systemManager).getNotification(
            NotificationManager.crewCheckInNotificationTag(group),
            NotificationManager.crewCheckInNotificationId("fingerprint-$member")
        )

    private fun Notification?.title() = this?.extras?.getString(Notification.EXTRA_TITLE)

    private fun Notification?.body() = this?.extras?.getString(Notification.EXTRA_TEXT)

    @Test
    fun `muted group suppresses invite and routine check-in, but not urgent SOS`() {
        mutedConversations += groupPeerID

        manager.showGroupInviteNotification(
            groupPeerID,
            "Trail Crew",
            "you joined Trail Crew, invited by alice"
        )
        checkIn("alice", CrewCheckInStatus.SAFE, battery = 80, hasLocation = true)

        assertNull(
            shadowOf(systemManager).getNotification(
                NotificationManager.groupInviteNotificationId(groupPeerID)
            )
        )
        assertNull(checkInOf("alice"))

        checkIn("alice", CrewCheckInStatus.SOS, battery = 18, hasLocation = true)
        val urgent = requireNotNull(checkInOf("alice"))
        assertEquals(NotificationManager.CREW_CHECK_IN_CHANNEL_ID, urgent.channelId)
        assertEquals(NotificationCompat.CATEGORY_ALARM, urgent.category)
        assertEquals("alice sent SOS · Trail Crew", urgent.title())
        assertEquals("SOS · Location shared · 18%", urgent.body())
        assertEquals("Urgent crew check-in", urgent.publicVersion.title())
    }

    @Test
    fun `crew check-in posts on dedicated channel, deep links to Crew Radar, and clears with the chat`() {
        assertNotNull(
            systemManager.getNotificationChannel(NotificationManager.CREW_CHECK_IN_CHANNEL_ID)
        )

        checkIn("alice", CrewCheckInStatus.NEED_HELP, battery = 25, hasLocation = true)
        checkIn("bob", CrewCheckInStatus.AT_MEETUP)

        val urgent = requireNotNull(checkInOf("alice"))
        val routine = requireNotNull(checkInOf("bob"))
        assertEquals("alice needs help · Trail Crew", urgent.title())
        assertEquals("bob · Trail Crew", routine.title())
        assertEquals("At meetup", routine.body())
        assertEquals("Crew check-in", routine.publicVersion.title())

        val launchIntent = shadowOf(routine.contentIntent).savedIntent
        assertTrue(launchIntent.getBooleanExtra(NotificationManager.EXTRA_OPEN_PRIVATE_CHAT, false))
        assertTrue(launchIntent.getBooleanExtra(NotificationManager.EXTRA_OPEN_CREW_RADAR, false))
        assertEquals(groupPeerID, launchIntent.getStringExtra(NotificationManager.EXTRA_PEER_ID))

        NotificationManager.acknowledgeConversation(application, groupPeerID)
        assertNull(checkInOf("alice"))
        assertNull(checkInOf("bob"))
    }

    @Test
    fun `calls for help from two members stand side by side`() {
        checkIn("alice", CrewCheckInStatus.SOS)
        checkIn("bob", CrewCheckInStatus.NEED_HELP)
        checkIn("carol", CrewCheckInStatus.MOVING)

        assertEquals("alice sent SOS · Trail Crew", checkInOf("alice").title())
        assertEquals("bob needs help · Trail Crew", checkInOf("bob").title())
        assertEquals("Moving", checkInOf("carol").body())
    }

    @Test
    fun `a member's next check-in replaces their SOS`() {
        checkIn("alice", CrewCheckInStatus.SOS)
        checkIn("alice", CrewCheckInStatus.SAFE)

        assertEquals("Safe", checkInOf("alice").body())
        assertEquals(1, systemManager.activeNotifications.size)
    }

    @Test
    fun `a check-in that is not shown itself still takes down the SOS before it`() {
        checkIn("alice", CrewCheckInStatus.SOS)
        checkIn("bob", CrewCheckInStatus.SOS)

        mutedConversations += groupPeerID
        checkIn("alice", CrewCheckInStatus.SAFE)
        assertNull(checkInOf("alice"))
        assertNotNull(checkInOf("bob"))

        mutedConversations.clear()
        manager.setAppBackgroundState(false)
        manager.setCurrentPrivateChatPeer(groupPeerID)
        checkIn("bob", CrewCheckInStatus.SAFE)
        assertNull(checkInOf("bob"))
    }

    @Test
    fun `an open chat silences routine check-ins but not calls for help`() {
        manager.setAppBackgroundState(false)
        manager.setCurrentPrivateChatPeer(groupPeerID)

        checkIn("alice", CrewCheckInStatus.MOVING)
        checkIn("bob", CrewCheckInStatus.SOS)
        checkIn("carol", CrewCheckInStatus.NEED_HELP)

        assertNull(checkInOf("alice"))
        assertNotNull(checkInOf("bob"))
        assertNotNull(checkInOf("carol"))
    }

    @Test
    fun `the radar on screen clears and silences the check-ins of its group only`() {
        val otherGroup = "group_fedcba9876543210fedcba9876543210"
        checkIn("alice", CrewCheckInStatus.SOS)
        checkIn("alice", CrewCheckInStatus.SOS, group = otherGroup)
        manager.setAppBackgroundState(false)

        NotificationManager.onCrewRadarShown(application, groupPeerID)
        assertNull(checkInOf("alice"))
        assertNotNull(checkInOf("alice", otherGroup))

        checkIn("bob", CrewCheckInStatus.SOS)
        checkIn("bob", CrewCheckInStatus.SOS, group = otherGroup)
        assertNull(checkInOf("bob"))
        assertNotNull(checkInOf("bob", otherGroup))

        // In the background nobody sees the radar.
        manager.setAppBackgroundState(true)
        checkIn("bob", CrewCheckInStatus.SOS)
        assertNotNull(checkInOf("bob"))

        manager.setAppBackgroundState(false)
        NotificationManager.onCrewRadarHidden(otherGroup)
        checkIn("carol", CrewCheckInStatus.SOS)
        assertNull(checkInOf("carol"))
        NotificationManager.onCrewRadarHidden(groupPeerID)
        checkIn("carol", CrewCheckInStatus.SOS)
        assertNotNull(checkInOf("carol"))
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
        assertEquals("Reply in mesh chat", meshNotif.extras.getString(Notification.EXTRA_TITLE))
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

        manager.showGroupInviteNotification(groupPeerID, "Trail Crew", "you joined Trail Crew, invited by alice")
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
        assertEquals("Reply in mesh chat", meshNotif.extras.getString(Notification.EXTRA_TITLE))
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
    fun `viewing the group in foreground suppresses invite notifications`() {
        manager.setAppBackgroundState(false)
        manager.setCurrentPrivateChatPeer(groupPeerID)

        manager.showGroupInviteNotification(
            groupPeerID,
            "Trail Crew",
            "you joined Trail Crew, invited by alice"
        )

        assertNull(
            shadowOf(systemManager).getNotification(
                NotificationManager.groupInviteNotificationId(groupPeerID)
            )
        )
    }

    @Test
    fun `mesh mentions and geohash alerts still fire on pages above a chat where public timeline is hidden`() {
        manager.setAppBackgroundState(false)
        manager.setCurrentPrivateChatPeer(null)
        manager.setPublicTimelineVisible(false)

        manager.showMeshMentionNotification("alice", "hey @bob", senderPeerID = dmPeerID)
        assertTrue(shadowOf(systemManager).allNotifications.isNotEmpty())

        systemManager.cancelAll()
        manager.setCurrentGeohash("s0000")
        manager.showGeohashNotification(
            geohash = "s0000",
            senderNickname = "alice",
            messageContent = "hello @bob",
            isMention = true
        )
        assertTrue(shadowOf(systemManager).allNotifications.isNotEmpty())
    }

    @Test
    fun `group notification marks group conversation and keeps each sender name`() {
        manager.showGroupMessageNotification(groupPeerID, "Trail Crew", "alice", "I'm at the north gate")
        manager.showGroupMessageNotification(groupPeerID, "Trail Crew", "bob", "ok")

        val notification = shadowOf(systemManager).getNotification(groupPeerID.hashCode())
        // MessagingStyle replaces EXTRA_TITLE with "<conversationTitle>: <latestSender>" for groups.
        assertEquals("Trail Crew: bob", notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Trail Crew", notification.extras.getString(Notification.EXTRA_CONVERSATION_TITLE))
        val shortcut = ShortcutManagerCompat.getDynamicShortcuts(application)
            .firstOrNull { it.id == notification.shortcutId }
        assertEquals("Trail Crew", shortcut?.shortLabel?.toString())
        val launchIntent = shadowOf(notification.contentIntent).savedIntent
        assertEquals("Trail Crew", launchIntent.getStringExtra(NotificationManager.EXTRA_SENDER_NICKNAME))

        val style = messagingStyleOf(notification)
        assertTrue(style.isGroupConversation)
        assertEquals("Trail Crew", style.conversationTitle?.toString())
        assertEquals(
            listOf("alice" to "I'm at the north gate", "bob" to "ok"),
            style.messages.map { it.person?.name?.toString() to it.text?.toString() }
        )
        // Android groups consecutive senders by key before falling back to their names.
        style.messages.forEach { assertNull(it.person?.key) }
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        assertEquals("New private message", notification.publicVersion.title())
        assertEquals("Open bitchat to view it", notification.publicVersion.body())
        assertNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification.publicVersion))
        val markRead = shadowOf(notification.actions.single().actionIntent).savedIntent
        assertEquals(NotificationManager.ACTION_MARK_CONVERSATION_READ, markRead.action)
        assertEquals(groupPeerID, markRead.getStringExtra(NotificationManager.EXTRA_PEER_ID))
    }

    @Test
    fun `direct notification keeps one person when a contact changes name`() {
        manager.showPrivateMessageNotification(dmPeerID, "alice", "first")
        manager.showPrivateMessageNotification(dmPeerID, "alice renamed", "second")

        val style = messagingStyleOf(shadowOf(systemManager).getNotification(dmPeerID.hashCode()))
        assertFalse(style.isGroupConversation)
        assertNull(style.conversationTitle)
        assertEquals(
            listOf("alice renamed" to dmPeerID, "alice renamed" to dmPeerID),
            style.messages.map { it.person?.name?.toString() to it.person?.key }
        )
    }

    @Test
    fun `summary notification includes group name for single and multiple group messages`() {
        fun summaryLines(): Set<String> =
            shadowOf(systemManager).getNotification(999)
                .extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                .orEmpty().map(CharSequence::toString).toSet()

        manager.showPrivateMessageNotification(dmPeerID, "carol", "hey")
        manager.showGroupMessageNotification(groupPeerID, "Trail Crew", "alice", "north gate")
        assertEquals(
            setOf("carol: hey", "Trail Crew: alice: north gate"),
            summaryLines()
        )

        manager.showGroupMessageNotification(groupPeerID, "Trail Crew", "bob", "ok")
        assertEquals(
            setOf("carol: hey", "Trail Crew: 2 messages"),
            summaryLines()
        )
    }

    private fun messagingStyleOf(notification: Notification): NotificationCompat.MessagingStyle =
        requireNotNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification))

    @Test
    fun `private message notification with empty or whitespace nickname falls back instead of crashing shortcut publishing`() {
        manager.showPrivateMessageNotification(dmPeerID, "", "first message")

        val notification = shadowOf(systemManager).getNotification(dmPeerID.hashCode())
        assertNotNull(notification)
        assertEquals(dmPeerID, notification.extras.getString(Notification.EXTRA_TITLE))
        val shortcut = ShortcutManagerCompat.getDynamicShortcuts(application)
            .firstOrNull { it.id == notification.shortcutId }
        assertNotNull(shortcut)
        assertEquals(dmPeerID, shortcut?.shortLabel?.toString())

        manager.clearNotificationsForSender(dmPeerID)
        manager.showPrivateMessageNotification(dmPeerID, "   ", "second message")
        val whitespaceNotification = shadowOf(systemManager).getNotification(dmPeerID.hashCode())
        assertNotNull(whitespaceNotification)
        assertEquals(dmPeerID, whitespaceNotification.extras.getString(Notification.EXTRA_TITLE))
        val whitespaceShortcut = ShortcutManagerCompat.getDynamicShortcuts(application)
            .firstOrNull { it.id == whitespaceNotification.shortcutId }
        assertEquals(dmPeerID, whitespaceShortcut?.shortLabel?.toString())

        manager.clearNotificationsForSender(dmPeerID)
        manager.showPrivateMessageNotification(dmPeerID, " ".repeat(45) + "alice", "third message")
        val paddedNotification = shadowOf(systemManager).getNotification(dmPeerID.hashCode())
        assertNotNull(paddedNotification)
        assertEquals("alice", paddedNotification.extras.getString(Notification.EXTRA_TITLE))
        val paddedShortcut = ShortcutManagerCompat.getDynamicShortcuts(application)
            .firstOrNull { it.id == paddedNotification.shortcutId }
        assertEquals("alice", paddedShortcut?.shortLabel?.toString())

        manager.clearNotificationsForSender(dmPeerID)
        manager.showPrivateMessageNotification(dmPeerID, "a".repeat(39) + "😀", "emoji boundary")
        val emojiNotification = shadowOf(systemManager).getNotification(dmPeerID.hashCode())
        assertNotNull(emojiNotification)
        val emojiShortcut = ShortcutManagerCompat.getDynamicShortcuts(application)
            .firstOrNull { it.id == emojiNotification.shortcutId }
        assertEquals("a".repeat(39), emojiShortcut?.shortLabel?.toString())
    }

    @Test
    fun `private message notification avoids leaking raw contact conversation ID when blank sender canonicalizes via ContactDirectory`() {
        val noiseKey = ByteArray(32) { 0x42 }
        val meshPeerID = ContactIdentityResolver.peerIdForNoiseKey(noiseKey)
        val contactConversationID = ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey)
        val mesh = mock<MeshService>()
        whenever(mesh.getPeerInfo(meshPeerID)).thenReturn(
            PeerInfo(
                id = meshPeerID,
                nickname = "",
                isConnected = true,
                isDirectConnection = true,
                noisePublicKey = noiseKey,
                signingPublicKey = null,
                isVerifiedNickname = false,
                lastSeen = 1L
            )
        )
        ContactDirectory.initialize(application) { mesh }
        assertEquals(contactConversationID, ContactDirectory.canonicalConversationId(meshPeerID))

        manager.showPrivateMessageNotification(meshPeerID, "", "headless mesh dm")

        val notification = shadowOf(systemManager).getNotification(contactConversationID.hashCode())
        assertNotNull(notification)
        assertEquals(meshPeerID, notification.extras.getString(Notification.EXTRA_TITLE))
        val launchIntent = shadowOf(notification.contentIntent).savedIntent
        assertEquals(
            meshPeerID,
            launchIntent.getStringExtra(NotificationManager.EXTRA_SENDER_NICKNAME)
        )
        val shortcut = ShortcutManagerCompat.getDynamicShortcuts(application)
            .firstOrNull { it.id == notification.shortcutId }
        assertEquals(meshPeerID, shortcut?.shortLabel?.toString())

        manager.clearNotificationsForSender(contactConversationID)
        manager.showPrivateMessageNotification(contactConversationID, "   ", "direct contact dm")
        val directContactNotification =
            shadowOf(systemManager).getNotification(contactConversationID.hashCode())
        assertNotNull(directContactNotification)
        assertEquals(
            meshPeerID,
            directContactNotification.extras.getString(Notification.EXTRA_TITLE)
        )
    }

    @Test
    fun `private message notification still posts when conversation shortcut publishing fails`() {
        val failingShortcutManager = NotificationManager(
            context = application,
            notificationManager = NotificationManagerCompat.from(application),
            isConversationMuted = { it in mutedConversations },
            resolveString = { resId, args -> resolveShippedString(resId, *args) },
            resolveShortcutIcon = { error("shortcut manager unavailable") }
        )
        failingShortcutManager.setAppBackgroundState(true)

        failingShortcutManager.showPrivateMessageNotification(dmPeerID, "alice", "still delivered")

        val notification = shadowOf(systemManager).getNotification(dmPeerID.hashCode())
        assertNotNull(notification)
        assertEquals("alice", notification.extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun `a reply that was not sent takes the place of its conversation, hidden on the lock screen`() {
        manager.showPrivateMessageNotification(dmPeerID, "alice", "are you there?")
        val opened = shadowOf(systemManager).size()
        assertTrue(opened > 0)

        NotificationManager.showReplyNotSent(application, dmPeerID, "alice", "on my way")

        val conversationID = ContactDirectory.canonicalConversationId(dmPeerID)
        val id = conversationID.hashCode()
        assertEquals(1, shadowOf(systemManager).size())
        val notification = shadowOf(systemManager).getNotification(id)
        assertEquals("Reply to alice not sent", notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("on my way", notification.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        val public = notification.publicVersion.extras
        assertFalse(public.getString(Notification.EXTRA_TITLE)!!.contains("alice"))
        assertFalse(public.getString(Notification.EXTRA_TEXT)!!.contains("on my way"))
        val launchIntent = shadowOf(notification.contentIntent).savedIntent
        assertTrue(launchIntent.getBooleanExtra(NotificationManager.EXTRA_OPEN_PRIVATE_CHAT, false))
        assertEquals(conversationID, launchIntent.getStringExtra(NotificationManager.EXTRA_PEER_ID))

        manager.clearNotificationsForSender(dmPeerID)
        assertNull(shadowOf(systemManager).getNotification(id))
    }

    @Test
    fun `the summary of several places says in full what happened in each`() {
        fun show(geohash: String, isMention: Boolean = false, isReply: Boolean = false) =
            manager.showGeohashNotification(
                geohash = geohash,
                senderNickname = "alice",
                messageContent = "synthetic",
                isMention = isMention,
                isReply = isReply,
                isFirstMessage = false
            )
        show("s0000", isMention = true)
        show("s0000")
        show("s0001", isReply = true)
        show("s0002")

        val lines = systemManager.activeNotifications.map { it.notification }
            .single {
                it.extras.getString(Notification.EXTRA_TITLE_BIG) ==
                    resolveShippedString(R.string.notification_new_location_messages)
            }
            .extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            .orEmpty().map(CharSequence::toString)

        assertEquals(
            setOf(
                resolveShippedString(R.string.notification_mentions_in, "#s0000") + " (+1)",
                resolveShippedString(R.string.notification_geohash_reply_in, "#s0001"),
                resolveShippedString(R.string.notification_messages_in, "#s0002") + " (1)"
            ),
            lines.toSet()
        )
    }

    @Test
    fun `geohash DM notifications omit ShortcutManager shortcuts, avoid raw ID titles, and retire legacy IDs raw`() {
        val pubkey = "ab12cd34".repeat(8)
        val geoID = "nostr_geo_u4pruy_$pubkey"
        val legacyAlias = "nostr_${pubkey.take(16)}"

        manager.showPrivateMessageNotification(
            senderPeerID = geoID,
            senderNickname = "   ",
            messageContent = "hi from location"
        )

        val notification = shadowOf(systemManager).getNotification(geoID.hashCode())
        assertNotNull(notification)
        assertNull(notification!!.shortcutId)
        assertEquals(resolveShippedString(R.string.unknown), notification.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(ShortcutManagerCompat.getDynamicShortcuts(application).isEmpty())

        // Simulate a pre-upgrade notification posted under raw legacyAlias, then seed the legacy
        // geohash registry so canonicalConversationId(legacyAlias) maps to geoID.
        manager.showPrivateMessageNotification(
            senderPeerID = legacyAlias,
            senderNickname = "LegacyPeer",
            messageContent = "old geo msg"
        )
        assertNotNull(shadowOf(systemManager).getNotification(legacyAlias.hashCode()))
        com.bitchat.android.nostr.GeohashConversationRegistry.set(legacyAlias, "u4pruy", pubkey)
        try {
            manager.retireLegacyConversationNotification(legacyAlias)
            assertNull(shadowOf(systemManager).getNotification(legacyAlias.hashCode()))
            assertNotNull(shadowOf(systemManager).getNotification(geoID.hashCode()))
        } finally {
            com.bitchat.android.nostr.GeohashConversationRegistry.clear()
        }
    }
}
