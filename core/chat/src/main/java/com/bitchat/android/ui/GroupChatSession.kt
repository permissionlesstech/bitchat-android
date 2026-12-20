package com.bitchat.android.ui

import android.content.Context
import com.bitchat.android.core.chat.R
import com.bitchat.android.di.ChatSessionScope
import com.bitchat.android.di.ChatSessionScoped
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupCommandResult
import com.bitchat.android.groups.GroupContact
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.groups.MemberRoute
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Private groups as the chat screens use them: the list, sending into one, `/group`, and the
 * changes the group sheets make. The groups themselves run in the identity's [GroupRuntime],
 * with or without a screen; this is the session's side of it, on the session's scope.
 *
 * Moved out of ChatViewModel with the rest of the session.
 */
@ChatSessionScoped
class GroupChatSession @Inject constructor(
    @ApplicationContext private val context: Context,
    private val groupRuntime: GroupRuntime,
    private val state: ChatState,
    private val privateChatManager: PrivateChatManager,
    private val sessionMesh: ChatSessionMesh,
    @ChatSessionScope private val scope: CoroutineScope,
) : GroupCommands {

    val groups: StateFlow<List<BitchatGroup>> get() = groupRuntime.groups

    /** Groups we were added to and have not opened yet. */
    val unseenGroupIDs: StateFlow<Set<String>> get() = groupRuntime.unseenGroupIDs

    /** [onAccepted] gets false when the message was refused, so that its draft can be kept. */
    override fun sendGroupMessage(
        content: String,
        groupPeerID: String,
        onAccepted: (Boolean) -> Unit
    ) {
        scope.launch { onAccepted(groupRuntime.send(content, groupPeerID)) }
    }

    /**
     * Runs `/group ...` and reports its outcome to [onResult]. A command that opened a group
     * selects it first, so the outcome lands in that group's chat, and hands it to [onOpenGroup]
     * for the caller to show.
     */
    override fun handleGroupCommand(
        arguments: List<String>,
        onOpenGroup: (conversationID: String) -> Unit,
        onResult: (String) -> Unit
    ) {
        val value = arguments.drop(1).joinToString(" ")
        val openGroup = state.getSelectedPrivateChatPeerValue()?.takeIf(GroupIds::isGroup)
        scope.launch {
            val result = when (arguments.firstOrNull()?.lowercase()) {
                "create" -> groupRuntime.create(value)
                "invite" -> groupRuntime.inviteByName(openGroup, value)
                "remove" -> groupRuntime.removeByName(openGroup, value)
                "leave" -> groupRuntime.leave(openGroup)
                "list" -> groupRuntime.list()
                else -> GroupCommandResult(false, context.getString(R.string.group_usage))
            }
            result.conversationID?.let { conversationID ->
                privateChatManager.startPrivateChat(conversationID, sessionMesh.unified)
                onOpenGroup(conversationID)
            }
            onResult(result.message)
        }
    }

    override fun groupCommandsMeshOnlyMessage(): String =
        context.getString(R.string.group_commands_mesh_only)

    /** Creates a group with the people who were picked. The caller opens it from [onResult]. */
    fun createGroup(
        name: String,
        invitees: List<String>,
        onResult: (GroupCommandResult) -> Unit
    ) {
        scope.launch { onResult(groupRuntime.create(name, invitees)) }
    }

    /** Runs a change from the group info sheet. [onResult] is called on the main thread. */
    fun changeGroup(
        change: suspend GroupRuntime.() -> GroupCommandResult,
        onResult: (GroupCommandResult) -> Unit
    ) {
        scope.launch { onResult(groupRuntime.change()) }
    }

    suspend fun inviteCandidates(): List<GroupContact> = groupRuntime.inviteCandidates()

    suspend fun memberRoutes(groupPeerID: String): Map<String, MemberRoute> =
        groupRuntime.memberRoutes(groupPeerID)
}
