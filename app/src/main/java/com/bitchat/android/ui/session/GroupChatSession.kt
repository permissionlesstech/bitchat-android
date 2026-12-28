package com.bitchat.android.ui.session

import com.bitchat.android.model.BitchatMessage
import android.app.Application
import com.bitchat.android.R
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupCommandResult
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.miniapps.MiniApps
import com.bitchat.android.ui.ChatState
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Coordinates Private Group UI actions against [GroupRuntime].
 */
@ActivityRetainedScoped
class GroupChatSession @Inject constructor(
    private val application: Application,
    private val groupRuntime: GroupRuntime,
    private val state: ChatState,
    private val sessionScope: ChatSessionScope
) {
    val groups: StateFlow<List<BitchatGroup>> = groupRuntime.groups
    val miniApps: MiniApps get() = groupRuntime.miniApps

    /** [onAccepted] gets false when the message was refused; the chat then says why. */
    fun sendGroupMessage(
        content: String,
        groupPeerID: String,
        onAccepted: (Boolean) -> Unit = {}
    ) {
        sessionScope.scope.launchSend(onAccepted) { groupRuntime.send(content, groupPeerID) }
    }

    /** Sends [message], which the group's conversation already shows as failed, once more. */
    suspend fun resend(message: BitchatMessage, groupPeerID: String): Boolean =
        groupRuntime.sendPrepared(message.id, message.content, groupPeerID)

    /** Runs `/group ...` and reports its outcome to [onResult]. */
    fun handleGroupCommand(
        arguments: List<String>,
        onOpenGroup: (String) -> Unit,
        onResult: (String) -> Unit
    ) {
        val value = arguments.drop(1).joinToString(" ")
        val openGroup = state.getSelectedPrivateChatPeerValue()?.takeIf(GroupIds::isGroup)
        sessionScope.scope.launch {
            val result = when (arguments.firstOrNull()?.lowercase()) {
                "create" -> groupRuntime.create(value)
                "invite" -> groupRuntime.inviteByName(openGroup, value)
                "remove" -> groupRuntime.removeByName(openGroup, value)
                "leave" -> groupRuntime.leave(openGroup)
                "list" -> groupRuntime.list()
                else -> GroupCommandResult(
                    false,
                    application.getString(R.string.group_usage)
                )
            }
            result.conversationID?.let(onOpenGroup)
            onResult(result.message)
        }
    }

    /** Creates a group with the people who were picked. [onResult] runs once it is open. */
    fun createGroup(
        name: String,
        invitees: List<String>,
        onOpenGroup: (String) -> Unit,
        onResult: (GroupCommandResult) -> Unit
    ) {
        sessionScope.scope.launch {
            val result = groupRuntime.create(name, invitees)
            result.conversationID?.let(onOpenGroup)
            onResult(result)
        }
    }

    /** Runs a change from the group info sheet. [onResult] is called on the main thread. */
    fun changeGroup(
        change: suspend GroupRuntime.() -> GroupCommandResult,
        onResult: (GroupCommandResult) -> Unit
    ) {
        sessionScope.scope.launch { onResult(groupRuntime.change()) }
    }

    suspend fun inviteCandidates() = groupRuntime.inviteCandidates()

    suspend fun memberRoutes(groupPeerID: String) = groupRuntime.memberRoutes(groupPeerID)

    fun liveVoiceTarget(groupPeerID: String) = groupRuntime.liveVoiceTarget(groupPeerID)

    fun liveListenerCount(groupPeerID: String) = groupRuntime.liveListenerCount(groupPeerID)

    fun internetListenerCount(groupPeerID: String) = groupRuntime.internetListenerCount(groupPeerID)

    fun internetOnlyListenerCount(groupPeerID: String) =
        groupRuntime.internetOnlyListenerCount(groupPeerID)

    fun canReachWalkieOverInternet(groupPeerID: String) =
        groupRuntime.canReachWalkieOverInternet(groupPeerID)

    fun prepareLiveVoice(groupPeerID: String) = groupRuntime.prepareLiveVoice(groupPeerID)
}
