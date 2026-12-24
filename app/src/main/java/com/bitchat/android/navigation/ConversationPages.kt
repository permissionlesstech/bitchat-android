package com.bitchat.android.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.ui.chat.ChatViewModel

/**
 * Moves between the pages of private conversations, and keeps the active chat in step with them.
 *
 * [chatViewModel] stays lazy because creating it starts the chat session, which waits for the
 * first screen.
 */
internal class ConversationPages(
    private val navigator: AppNavigator,
    chatViewModel: Lazy<ChatViewModel>,
    private val isChangingConfigurations: () -> Boolean
) {
    private val chatViewModel by chatViewModel

    /** A chat and the pages about it are one conversation, which ends with the last of them. */
    fun endChatUnlessStillOpen(left: ConversationRoute) {
        // Turned, or in another language or text size: the same page is about to show again.
        if (isChangingConfigurations()) return
        if (!navigator.staysInConversation(left)) {
            chatViewModel.endPrivateChatIfShowing(left.conversationID)
        }
    }

    /**
     * A page about a chat that is back in front makes that chat the active one again, which another
     * chat above it may have been. The chat itself does so when it shows.
     */
    @Composable
    fun ResumeChatEffect(route: ConversationRoute) {
        LaunchedEffect(route) {
            if (navigator.isChatOpen(route.conversationID)) {
                chatViewModel.resumePrivateChat(route.conversationID)
            }
        }
    }

    fun openMember(member: GroupMember) {
        val conversationID = ContactIdentityResolver
            .contactConversationIdForFingerprint(member.fingerprint) ?: return
        chatViewModel.rememberNameOf(member.fingerprint, member.nickname)
        navigator.goTo(ConversationInfoRoute(conversationID))
    }

    /** Goes back to a chat that is still open below, and opens it on top otherwise. */
    fun openChatFromPage(conversationID: String) {
        if (returnToOpenChat(conversationID)) return
        chatViewModel.showPrivateChatSheet(
            conversationID,
            onOpening = { navigator.popTo(PrivateChatRoute(conversationID)) }
        )
    }

    /** Goes back to a chat that is still open and loaded. Returns false if there is none. */
    fun returnToOpenChat(conversationID: String): Boolean {
        val isLoaded = chatViewModel.loadedConversationID.value
            ?.let { chatViewModel.isSameConversation(it, conversationID) } == true
        return isLoaded && navigator.popTo(PrivateChatRoute(conversationID))
    }
}
