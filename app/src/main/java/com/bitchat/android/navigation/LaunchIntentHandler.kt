package com.bitchat.android.navigation

import android.content.Intent
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.invite.ChannelShare
import com.bitchat.android.invite.InviteLink
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.geohash.geohashLevelForLength

/** Opens what the user tapped outside the app: a notification or a link. */
internal class LaunchIntentHandler(
    private val state: LaunchIntentState,
    private val navigator: AppNavigator,
    private val pages: ConversationPages,
    private val notificationManager: NotificationManager,
    chatViewModel: Lazy<ChatViewModel>
) {
    private val chatViewModel by chatViewModel

    /** To be called once [LaunchIntentPolicy.canDeliver] allows it. */
    fun deliverPending() {
        val pending = state.consumePendingIntent() ?: return
        handleNotificationIntent(pending)
        handleExternalUriIntent(pending)
    }

    private fun handleNotificationIntent(intent: Intent) {
        val shouldOpenPrivateChat = intent.getBooleanExtra(
            NotificationManager.EXTRA_OPEN_PRIVATE_CHAT,
            false
        )
        val shouldOpenGeohashChat = intent.getBooleanExtra(
            NotificationManager.EXTRA_OPEN_GEOHASH_CHAT,
            false
        )
        val shouldOpenPlaceFeed = intent.getBooleanExtra(
            NotificationManager.EXTRA_OPEN_PLACE_FEED,
            false
        )

        when {
            shouldOpenPlaceFeed -> openPlaceFeed()
            shouldOpenPrivateChat -> openPrivateChat(intent)
            shouldOpenGeohashChat -> openGeohashChat(intent)
        }
    }

    private fun openPlaceFeed() {
        if (navigator.popTo(ChatRoute)) {
            navigator.goTo(PlaceFeedRoute)
            notificationManager.clearPlaceFeedNotifications()
        }
    }

    private fun openPrivateChat(intent: Intent) {
        val peerID = intent.getStringExtra(NotificationManager.EXTRA_PEER_ID)
        val openCrewRadar = GroupIds.isGroup(peerID) &&
            intent.getBooleanExtra(NotificationManager.EXTRA_OPEN_CREW_RADAR, false)
        if (peerID != null && openCrewRadar && pages.returnToOpenChat(peerID)) {
            // A call for help also notifies over its own chat. Closing that chat to open
            // it again could end it on the way, and with it the request for the radar.
            chatViewModel.showCrewRadar(peerID)
            chatViewModel.clearNotificationsForSender(peerID)
        } else if (peerID != null && navigator.popTo(ChatRoute)) {
            chatViewModel.showPrivateChatSheet(
                peerID,
                openCrewRadar = openCrewRadar,
                onOpening = { navigator.goTo(MeshPeerListRoute) }
            )
            chatViewModel.clearNotificationsForSender(peerID)
        }
    }

    private fun openGeohashChat(intent: Intent) {
        val geohash = intent.getStringExtra(NotificationManager.EXTRA_GEOHASH)
        if (geohash != null && navigator.popTo(ChatRoute)) {
            val level = when (geohash.length) {
                7 -> GeohashChannelLevel.BLOCK
                6 -> GeohashChannelLevel.NEIGHBORHOOD
                5 -> GeohashChannelLevel.CITY
                4 -> GeohashChannelLevel.PROVINCE
                2 -> GeohashChannelLevel.REGION
                else -> GeohashChannelLevel.CITY
            }
            val channelId = ChannelID.Location(GeohashChannel(level, geohash))
            chatViewModel.selectLocationChannel(channelId)
            chatViewModel.setCurrentGeohash(geohash)
            chatViewModel.clearNotificationsForGeohash(geohash)
        }
    }

    private fun handleExternalUriIntent(intent: Intent) {
        val uri = intent.data ?: return
        routeExternalDeepLink(
            rawUri = uri.toString(),
            scheme = uri.scheme,
            host = uri.host,
            navigator = navigator,
            onVerifyScan = chatViewModel::scanQR,
            onEndPrivateChat = chatViewModel::endPrivateChat,
            onSelectGeohash = { geohash ->
                val channel = GeohashChannel(geohashLevelForLength(geohash.length), geohash)
                chatViewModel.selectLocationChannel(ChannelID.Location(channel))
                chatViewModel.setCurrentGeohash(geohash)
                chatViewModel.clearNotificationsForGeohash(geohash)
            }
        )
    }
}

/** Opens a verification, invite or channel link. False if it is none, or the chat is not ready. */
internal fun routeExternalDeepLink(
    rawUri: String,
    scheme: String?,
    host: String?,
    navigator: AppNavigator,
    onVerifyScan: (String) -> Unit,
    onEndPrivateChat: () -> Unit,
    onSelectGeohash: (String) -> Unit
): Boolean {
    if (scheme.equals("bitchat", ignoreCase = true) && host.equals("verify", ignoreCase = true)) {
        // Never push verification over the startup error or an uninitialized stack; always unwind
        // cleanly to ChatRoute first and pass peerID = null so stale private-chat selection
        // cannot bleed into an external verification deep link.
        if (!navigator.popTo(ChatRoute)) return false
        navigator.goTo(VerificationRoute(peerID = null))
        onVerifyScan(rawUri)
        return true
    }

    if (InviteLink.parse(rawUri) != null) {
        // External invites never auto-accept silently: unwind to ChatRoute and ask first (without
        // starting the camera scanner).
        if (!navigator.popTo(ChatRoute)) return false
        onEndPrivateChat()
        navigator.goTo(FriendInviteRoute(initialInput = rawUri, opensAddTab = true))
        return true
    }

    val geohash = ChannelShare.parseGeohashDeepLink(rawUri)
    if (geohash != null) {
        if (!navigator.popTo(ChatRoute)) return false
        onEndPrivateChat()
        onSelectGeohash(geohash)
        return true
    }

    return false
}
