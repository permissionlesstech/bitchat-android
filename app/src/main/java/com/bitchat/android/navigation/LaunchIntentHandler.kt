package com.bitchat.android.navigation

import android.content.Intent
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.ui.ChatViewModel

/** Opens what the user tapped outside the app: a notification or a verification link. */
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
        handleVerificationIntent(pending)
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
            shouldOpenPlaceFeed -> {
                if (navigator.popTo(ChatRoute)) {
                    navigator.goTo(PlaceFeedRoute)
                    notificationManager.clearPlaceFeedNotifications()
                }
            }
            shouldOpenPrivateChat -> {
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
            shouldOpenGeohashChat -> {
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
        }
    }

    private fun handleVerificationIntent(intent: Intent) {
        val uri = intent.data ?: return
        if (uri.scheme != "bitchat" || uri.host != "verify") return

        // Never push verification over the startup error or an uninitialized stack; always unwind
        // cleanly to ChatRoute first and pass peerID = null so stale private-chat selection
        // cannot bleed into an external verification deep link.
        if (!navigator.popTo(ChatRoute)) return
        navigator.goTo(VerificationRoute(peerID = null))
        chatViewModel.scanQR(uri.toString())
    }
}
