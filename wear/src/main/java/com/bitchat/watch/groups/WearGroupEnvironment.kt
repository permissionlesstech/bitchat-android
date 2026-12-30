package com.bitchat.watch.groups

import android.content.Context
import androidx.annotation.StringRes
import com.bitchat.android.groups.CrewCheckInPayload
import com.bitchat.android.groups.GroupEngineHost
import com.bitchat.android.groups.GroupMesh
import com.bitchat.android.groups.GroupText
import com.bitchat.android.groups.MeshGroupEnvironment
import com.bitchat.android.groups.PendingState
import com.bitchat.android.nostr.NostrKeys
import com.bitchat.android.services.AppStateStore
import com.bitchat.watch.R
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.notification.WearNotificationCoordinator
import com.bitchat.watch.ui.WearChatState

/** Connects the group logic to the watch, which has no internet and so no Nostr. */
class WearGroupEnvironment internal constructor(
    context: Context,
    host: GroupEngineHost
) : MeshGroupEnvironment(context, host) {
    private val notifications get() = WearNotificationCoordinator.getInstance(context)

    override val mesh: GroupMesh get() = WearMeshService.getOrCreate(context)

    override val nickname: String get() = WearMeshService.getOrCreate(context).nickname

    override fun myNostrIdentity(): NostrKeys? = null

    override fun favoriteNostrPubkeyHex(fingerprint: String): String? = null

    /** The watch has no way to block anyone yet. */
    override fun isBlocked(fingerprint: String, nostrPubkeyHex: String?): Boolean = false

    override val isNostrConnected: Boolean get() = false

    override fun sendStateViaNostr(
        payload: ByteArray,
        kind: PendingState,
        pubkeyHex: String,
        conversationID: String?,
        recipientFingerprint: String,
        onResult: (Boolean) -> Unit
    ) = host.post { onResult(false) }

    override fun sendMessageViaNostr(
        payload: ByteArray,
        pubkeyHex: String,
        conversationID: String?,
        recipientFingerprint: String,
        onResult: (Boolean) -> Unit
    ) = host.post { onResult(false) }

    override fun deleteConversation(conversationID: String) {
        liveVoice.discardGroup(conversationID)
        AppStateStore.deletePrivateConversation(conversationID)
        WearChatState.forget(conversationID)
        notifications.clearGroup(conversationID)
    }

    override fun isViewing(conversationID: String): Boolean = WearChatState.isViewing(conversationID)

    override fun notify(conversationID: String, title: String, text: String) {
        WearChatState.onPrivateMessageArrived(conversationID)
        notifications.onGroupMessage(conversationID, title, text)
    }

    override fun notifyGroupInvite(conversationID: String, groupName: String, notice: String) =
        notifications.onGroupEvent(
            conversationID,
            context.getString(R.string.notification_group_invite_title, groupName),
            notice
        )

    override fun notifyGroupRemoved(conversationID: String, groupName: String) =
        notifications.onGroupEvent(
            conversationID,
            context.getString(R.string.notification_group_removed_title, groupName),
            context.getString(R.string.notification_group_removed_body),
            opensGroup = false
        )

    /** Whom the group's admins are changes nothing on the watch; the chat says it. */
    override fun notifyGroupAdminChanged(
        conversationID: String,
        groupName: String,
        isNowAdmin: Boolean
    ) = Unit

    override fun notifyCrewCheckIn(
        conversationID: String,
        groupName: String,
        senderNickname: String,
        senderFingerprint: String,
        checkIn: CrewCheckInPayload,
        hasLocation: Boolean
    ) {
        if (!isViewing(conversationID)) WearChatState.onPrivateMessageArrived(conversationID)
        notifications.onCrewCheckIn(
            conversationID, groupName, senderNickname, senderFingerprint, checkIn, hasLocation
        )
    }

    override fun text(id: GroupText, vararg arguments: Any): String =
        context.getString(id.resource, *arguments)

    @get:StringRes
    private val GroupText.resource: Int
        get() = when (this) {
            GroupText.JOINED -> R.string.group_joined
            GroupText.LEFT -> R.string.group_left
            GroupText.REMOVED_FROM -> R.string.group_removed_from
            GroupText.SELF_PROMOTED -> R.string.group_self_promoted
            GroupText.SELF_DEMOTED -> R.string.group_self_demoted
            GroupText.NOTIFICATION_TITLE -> R.string.group_notification_title
            GroupText.MESSAGE_NOT_DELIVERED -> R.string.group_message_not_delivered
            GroupText.MESSAGE_TOO_LONG -> R.string.group_message_too_long
            GroupText.SEND_FAILED -> R.string.group_send_failed
            GroupText.STILL_LOADING -> R.string.group_still_loading
            GroupText.LEAVE_FAILED -> R.string.group_leave_failed
            // The rest answers commands that only the phone has.
            else -> R.string.group_unavailable
        }
}
