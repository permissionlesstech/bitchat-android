package com.bitchat.android.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitchat.android.di.CurrentSession
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupCommandResult
import com.bitchat.android.groups.GroupContact
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.groups.MemberRoute
import com.bitchat.android.navigation.Navigator
import com.bitchat.android.navigation.openPrivateChat
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** The groups card of the network view. */
internal data class GroupSectionUi(
    val groups: List<BitchatGroup>,
    val myFingerprint: String,
    /** Groups with unread messages, and groups we were added to and have not opened yet. */
    val unreadConversationIDs: Set<String>,
)

/**
 * Private groups for the screens that show them: the groups card of the network view, the sheet
 * that creates one, and a group chat's info sheet. The groups live in the session's
 * [GroupChatSession]; this class reads it and forwards what the sheets ask.
 */
@HiltViewModel
class GroupsViewModel @Inject constructor(
    @CurrentSession private val groupSession: GroupChatSession,
    @CurrentSession private val state: ChatState,
    @CurrentSession private val sessionMesh: ChatSessionMesh,
    private val navigator: Navigator,
) : ViewModel() {

    val groups: StateFlow<List<BitchatGroup>> get() = groupSession.groups
    val connectedPeers: StateFlow<List<String>> get() = state.connectedPeers
    val peerSessionStates: StateFlow<Map<String, String>> get() = state.peerSessionStates

    private fun sectionNow(): GroupSectionUi? =
        if (state.selectedLocationChannel.value is ChannelID.Location) null
        else GroupSectionUi(
            groups = groupSession.groups.value,
            myFingerprint = getMyFingerprint(),
            unreadConversationIDs =
                state.unreadPrivateMessages.value + groupSession.unseenGroupIDs.value,
        )

    /** Null while a location channel is selected: groups belong to the mesh. */
    internal val section: StateFlow<GroupSectionUi?> = combine(
        groupSession.groups,
        groupSession.unseenGroupIDs,
        state.unreadPrivateMessages,
        state.selectedLocationChannel,
    ) { _, _, _, _ -> sectionNow() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), sectionNow())

    fun getMyFingerprint(): String = sessionMesh.unified.getIdentityFingerprint()

    /** Creates a group with the people who were picked, and opens its chat once it exists. */
    fun createGroup(
        name: String,
        invitees: List<String>,
        onResult: (GroupCommandResult) -> Unit
    ) {
        groupSession.createGroup(name, invitees) { result ->
            result.conversationID?.let(navigator::openPrivateChat)
            onResult(result)
        }
    }

    /** Runs a change from the group info sheet. [onResult] is called on the main thread. */
    fun changeGroup(
        change: suspend GroupRuntime.() -> GroupCommandResult,
        onResult: (GroupCommandResult) -> Unit
    ) = groupSession.changeGroup(change, onResult)

    suspend fun groupInviteCandidates(): List<GroupContact> = groupSession.inviteCandidates()

    suspend fun groupMemberRoutes(groupPeerID: String): Map<String, MemberRoute> =
        groupSession.memberRoutes(groupPeerID)
}
