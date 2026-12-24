package com.bitchat.android.ui.chat

import com.bitchat.android.bridge.BridgeRuntime
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.PrivateChatManager
import com.bitchat.android.chat.VerificationHandler
import com.bitchat.android.chat.session.GroupChatSession
import com.bitchat.android.chat.session.MeshAccess
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.services.DataManager
import com.bitchat.android.ui.composer.bridgedMentionCandidates
import com.bitchat.android.ui.composer.geohashMentionCandidates
import com.bitchat.android.ui.composer.groupMentionCandidates
import com.bitchat.android.ui.composer.meshMentionCandidates
import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject

/** Knows who can be mentioned in each kind of chat. */
@ActivityRetainedScoped
class MentionCandidates @Inject constructor(
    private val state: ChatState,
    private val dataManager: DataManager,
    private val privateChatManager: PrivateChatManager,
    private val verificationHandler: VerificationHandler,
    private val groupChatSession: GroupChatSession,
    private val bridgeRuntime: BridgeRuntime,
    private val meshAccess: MeshAccess
) {
    /** Who can be mentioned in the public chat on screen. */
    fun inPublicChat(): List<String> =
        if (state.getCurrentChannelValue() == null && state.selectedLocationChannel.value is ChannelID.Location) {
            geohashMentionCandidates(
                people = state.geohashPeople.value,
                myNickname = state.getNicknameValue(),
                isPubkeyBlocked = ::isPubkeyBlocked
            )
        } else {
            nearby() + bridgedMentionCandidates(bridgeRuntime.uiState.value, ::isPubkeyBlocked)
        }

    /**
     * Who can be mentioned in a private chat: the members of a group, or [partnerName] and then
     * whoever is nearby. Nobody else is named in a chat with someone from a location channel.
     */
    fun inPrivateChat(
        peerID: String,
        partnerName: String,
        isLocationContact: Boolean
    ): List<String> = when {
        GroupIds.isGroup(peerID) -> groupChatSession.groups.value.firstOrNull { it.peerID == peerID }
            ?.let { groupMentionCandidates(it, verificationHandler.getMyFingerprint()) }
            .orEmpty()
        isLocationContact -> listOf(partnerName)
        else -> listOf(partnerName) + nearby()
    }

    private fun nearby(): List<String> = meshMentionCandidates(
        peerNicknames = meshAccess.unified.getPeerNicknames(),
        myPeerID = meshAccess.unified.myPeerID,
        isPeerBlocked = privateChatManager::isPeerBlocked
    )

    private fun isPubkeyBlocked(pubkeyHex: String): Boolean =
        dataManager.isGeohashUserBlocked(pubkeyHex.lowercase())
}
