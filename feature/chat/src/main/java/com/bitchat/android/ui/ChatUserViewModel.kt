package com.bitchat.android.ui

import com.bitchat.android.di.CurrentSession
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitchat.android.identity.scope.CurrentIdentity
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.navigation.Navigator
import com.bitchat.android.navigation.openPrivateChat
import com.bitchat.android.services.ContactDirectory
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class ChatUserUiState(
    /** The long-pressed message, or null when it is gone or there was none. */
    val message: BitchatMessage?,
    /** False on this device's own message: there is no one to act on. */
    val showUserActions: Boolean,
)

sealed interface ChatUserAction {
    data object PrivateMessage : ChatUserAction
    data object Block : ChatUserAction
}

/**
 * Actions on the user behind a long-pressed message: message them or block
 * them. Takes the key's nickname and message id.
 */
@HiltViewModel(assistedFactory = ChatUserViewModel.Factory::class)
class ChatUserViewModel @AssistedInject constructor(
    @Assisted("nickname") private val nickname: String,
    @Assisted("messageId") messageId: String?,
    @CurrentSession private val state: ChatState,
    @CurrentSession mesh: ChatSessionMesh,
    @CurrentSession geohashSession: GeohashSession,
    @CurrentSession messageSender: MessageSender,
    private val navigator: Navigator,
    @CurrentIdentity private val contactDirectory: ContactDirectory,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(
            @Assisted("nickname") nickname: String,
            @Assisted("messageId") messageId: String?,
        ): ChatUserViewModel
    }

    val uiState: StateFlow<ChatUserUiState> = combine(
        state.messages,
        state.channelMessages,
        state.nickname,
    ) { messages, channelMessages, myNickname ->
        uiStateFor(timelineMessage(messageId, messages, channelMessages), myNickname)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = uiStateFor(
            timelineMessage(messageId, state.messages.value, state.channelMessages.value),
            state.nickname.value,
        ),
    )

    private val userActions =
        MessageUserActions(state, mesh, geohashSession, messageSender, ::openPrivateChat)

    fun onAction(action: ChatUserAction) {
        when (action) {
            ChatUserAction.PrivateMessage ->
                userActions.sendPrivateMessage(nickname, uiState.value.message)
            ChatUserAction.Block -> userActions.block(nickname, uiState.value.message)
        }
    }

    private fun openPrivateChat(peerID: String) {
        navigator.openPrivateChat(contactDirectory.canonicalConversationId(peerID))
    }

    private fun uiStateFor(message: BitchatMessage?, myNickname: String) = ChatUserUiState(
        message = message,
        showUserActions = message?.sender != myNickname,
    )
}
