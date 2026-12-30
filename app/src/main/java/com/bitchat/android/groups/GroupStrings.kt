package com.bitchat.android.groups

import androidx.annotation.StringRes
import com.bitchat.android.R

/** The words for [this] in the user's language. */
@get:StringRes
internal val GroupText.stringRes: Int
    get() = when (this) {
        GroupText.ADMINS_ONLY -> R.string.group_admins_only
        GroupText.ALREADY_MEMBER -> R.string.group_already_member
        GroupText.CANNOT_DEMOTE_CREATOR -> R.string.group_cannot_demote_creator
        GroupText.CANNOT_REMOVE_CREATOR -> R.string.group_cannot_remove_creator
        GroupText.CONTACT_UNAVAILABLE -> R.string.group_contact_unavailable
        GroupText.CREATE_FAILED -> R.string.group_create_failed
        GroupText.CREATED -> R.string.group_created
        GroupText.DEMOTED -> R.string.group_demoted
        GroupText.FULL -> R.string.group_full
        GroupText.IDENTITY_NOT_READY -> R.string.group_identity_not_ready
        GroupText.INVITED -> R.string.group_invited
        GroupText.JOINED -> R.string.group_joined
        GroupText.LEAVE_FAILED -> R.string.group_leave_failed
        GroupText.LEFT -> R.string.group_left
        GroupText.LIST_HEADER -> R.string.group_list_header
        GroupText.LIST_LINE -> R.string.group_list_line
        GroupText.LIST_OWN_LINE -> R.string.group_list_own_line
        GroupText.MESSAGE_NOT_DELIVERED -> R.string.group_message_not_delivered
        GroupText.MESSAGE_TOO_LONG -> R.string.group_message_too_long
        GroupText.NAME_AMBIGUOUS -> R.string.group_name_ambiguous
        GroupText.NAME_TOO_LONG -> R.string.group_name_too_long
        GroupText.NONE -> R.string.group_none
        GroupText.NOT_A_MEMBER -> R.string.group_not_a_member
        GroupText.NOT_REACHABLE -> R.string.group_not_reachable
        GroupText.NOT_SUPPORTED -> R.string.group_not_supported
        GroupText.NOTIFICATION_TITLE -> R.string.group_notification_title
        GroupText.OPEN_FIRST -> R.string.group_open_first
        GroupText.PROMOTED -> R.string.group_promoted
        GroupText.REMOVED_FROM -> R.string.group_removed_from
        GroupText.REMOVED_MEMBER -> R.string.group_removed_member
        GroupText.ROTATE_FAILED -> R.string.group_rotate_failed
        GroupText.SELF_DEMOTED -> R.string.group_self_demoted
        GroupText.SELF_PROMOTED -> R.string.group_self_promoted
        GroupText.SEND_FAILED -> R.string.group_send_failed
        GroupText.STILL_LOADING -> R.string.group_still_loading
        GroupText.SUPPORT_UNKNOWN -> R.string.group_support_unknown
        GroupText.UNAVAILABLE -> R.string.group_unavailable
        GroupText.USAGE_CREATE -> R.string.group_usage_create
        GroupText.USAGE_INVITE -> R.string.group_usage_invite
        GroupText.USAGE_REMOVE -> R.string.group_usage_remove
        GroupText.USER_NOT_FOUND -> R.string.group_user_not_found
    }
