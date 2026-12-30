package com.bitchat.android.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavKey
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.ui.chat.ChatViewModel

/** Whether the activity is started. What one shows, another activity of the app cannot hide. */
internal class ActivityVisibility {
    /** Tells this activity apart from one that replaces it. */
    val owner = Any()

    var isStarted by mutableStateOf(false)
        private set

    /** Counts the starts, so coming back shows an open chat again. */
    var startGeneration by mutableIntStateOf(0)
        private set

    fun onStart() {
        isStarted = true
        startGeneration += 1
    }

    fun onStop() {
        isStarted = false
    }
}

/** Reports the private chat on screen, which is what marks its messages as read. */
@Composable
internal fun VisiblePrivateChatEffect(
    topRoute: NavKey?,
    visibility: ActivityVisibility,
    chatViewModel: ChatViewModel
) {
    val selectedPrivateChatPeer by chatViewModel.selectedPrivateChatPeer.collectAsState()
    val loadedConversationID by chatViewModel.loadedConversationID.collectAsState()
    val routeConversationID = when (topRoute) {
        is PrivateChatRoute -> topRoute.conversationID
        is WalkieTalkieRoute -> topRoute.peerID
        else -> null
    }
    val visiblePrivateChatID = selectedPrivateChatPeer?.takeIf { selected ->
        visibility.isStarted &&
            routeConversationID != null &&
            chatViewModel.isSameConversation(selected, routeConversationID)
    }
    val visibleHistoryLoaded = visiblePrivateChatID != null &&
        loadedConversationID?.let { chatViewModel.isSameConversation(visiblePrivateChatID, it) } == true
    LaunchedEffect(visiblePrivateChatID, visibleHistoryLoaded, visibility.startGeneration) {
        chatViewModel.setVisiblePrivateChat(visiblePrivateChatID, visibility.owner)
    }
}

/** Tells the notifications which public screen is open, and clears those it answers. */
@Composable
internal fun PublicScreenNotificationsEffect(
    topRoute: NavKey?,
    currentChannel: String?,
    selectedLocationChannel: ChannelID?,
    notificationManager: NotificationManager
) {
    LaunchedEffect(topRoute, currentChannel, selectedLocationChannel) {
        val placeFeedFocused = topRoute == PlaceFeedRoute
        val publicTimelineFocused = topRoute == ChatRoute
        notificationManager.setPublicTimelineVisible(publicTimelineFocused)
        notificationManager.setPlaceFeedVisible(placeFeedFocused)
        if (placeFeedFocused) {
            notificationManager.clearPlaceFeedNotifications()
        } else if (publicTimelineFocused) {
            if (selectedLocationChannel is ChannelID.Location) {
                notificationManager.clearNotificationsForGeohash(selectedLocationChannel.channel.geohash)
            } else if (currentChannel == null) {
                notificationManager.clearMeshMentionNotifications()
            }
        }
    }
}
