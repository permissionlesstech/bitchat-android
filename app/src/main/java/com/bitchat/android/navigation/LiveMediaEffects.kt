package com.bitchat.android.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.navigation3.runtime.NavKey
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.GroupIds

/** Tells live voice and video whether the app is in front. */
@Composable
internal fun AppForegroundEffect(
    liveVoiceManager: LiveVoiceManager,
    liveVideoManager: LiveVideoManager
) {
    val processLifecycleOwner = remember { ProcessLifecycleOwner.get() }
    DisposableEffect(processLifecycleOwner, liveVoiceManager, liveVideoManager) {
        val lifecycle = processLifecycleOwner.lifecycle
        val observer = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                liveVoiceManager.setAppForeground(true)
                liveVideoManager.setAppForeground(true)
            }

            override fun onStop(owner: LifecycleOwner) {
                liveVoiceManager.setAppForeground(false)
                liveVideoManager.setAppForeground(false)
            }
        }
        lifecycle.addObserver(observer)
        val started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        liveVoiceManager.setAppForeground(started)
        liveVideoManager.setAppForeground(started)
        onDispose {
            lifecycle.removeObserver(observer)
        }
    }
}

/**
 * Tells live voice and video which conversation is on screen. [connectedPeers] only restarts it: a
 * peer who comes or goes can change the mesh ID behind a contact.
 */
@Composable
internal fun VisibleConversationEffect(
    navigator: AppNavigator,
    topRoute: NavKey?,
    currentChannel: String?,
    selectedLocationChannel: ChannelID?,
    connectedPeers: List<String>,
    liveVoiceManager: LiveVoiceManager,
    liveVideoManager: LiveVideoManager
) {
    LaunchedEffect(topRoute, currentChannel, selectedLocationChannel, connectedPeers) {
        when {
            // The profile of someone whose chat is not open.
            topRoute is ConversationRoute && !navigator.isChatOpen(topRoute.conversationID) -> {
                liveVoiceManager.clearVisibleConversation()
                liveVideoManager.clearVisibleConversation()
            }
            topRoute is ConversationRoute &&
                GroupIds.isGroup(topRoute.conversationID) -> {
                liveVoiceManager.showGroup(topRoute.conversationID)
                liveVideoManager.clearVisibleConversation()
            }
            topRoute is ConversationRoute -> {
                val meshPeerID = ContactDirectory.resolve(topRoute.conversationID).meshPeerID
                    ?: topRoute.conversationID
                liveVoiceManager.showDirectMessage(meshPeerID)
                liveVideoManager.showDirectMessage(meshPeerID)
            }
            topRoute is WalkieTalkieRoute -> {
                if (topRoute.peerID != null && GroupIds.isGroup(topRoute.peerID)) {
                    liveVoiceManager.showGroup(topRoute.peerID)
                    liveVideoManager.clearVisibleConversation()
                } else if (topRoute.peerID != null) {
                    val meshPeerID = topRoute.meshPeerID
                        ?: ContactDirectory.resolve(topRoute.peerID).meshPeerID
                        ?: topRoute.peerID
                    liveVoiceManager.showDirectMessage(meshPeerID)
                    liveVideoManager.showDirectMessage(meshPeerID)
                } else {
                    liveVoiceManager.showPublicMesh()
                    liveVideoManager.showPublicMesh()
                }
            }
            topRoute == ChatRoute &&
                currentChannel == null &&
                selectedLocationChannel is ChannelID.Mesh -> {
                liveVoiceManager.showPublicMesh()
                liveVideoManager.showPublicMesh()
            }
            else -> {
                liveVoiceManager.clearVisibleConversation()
                liveVideoManager.clearVisibleConversation()
            }
        }
    }
}
