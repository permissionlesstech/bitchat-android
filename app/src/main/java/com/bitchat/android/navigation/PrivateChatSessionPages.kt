package com.bitchat.android.navigation

import com.bitchat.android.chat.session.PrivateChatSession

/**
 * Lets the session push and remove the pages of the chats it opens and closes. It may do so from
 * any thread, but only [runOnUiThread] may touch the back stack.
 */
internal fun PrivateChatSession.connectTo(navigator: AppNavigator, runOnUiThread: (Runnable) -> Unit) {
    navigator.onUserNavigation = this::cancelPendingOpen
    onNavigateToPrivateChat = { conversationID ->
        runOnUiThread {
            if (navigator.root == ChatRoute) {
                navigator.goTo(PrivateChatRoute(conversationID))
            }
        }
    }
    onClosePrivateChat = { conversationID ->
        runOnUiThread {
            navigator.removeMatching { route ->
                val routeConversationID = when (route) {
                    is ConversationRoute -> route.conversationID
                    is SecurityVerificationRoute -> route.conversationID
                    is WalkieTalkieRoute -> route.peerID
                    else -> null
                }
                routeConversationID != null &&
                    isSameConversation(routeConversationID, conversationID)
            }
        }
    }
}

internal fun PrivateChatSession.disconnectFrom(navigator: AppNavigator) {
    navigator.onUserNavigation = null
    // Its screen could no longer be pushed, so the open would be left half done.
    cancelPendingOpen()
    onNavigateToPrivateChat = null
    onClosePrivateChat = null
}
