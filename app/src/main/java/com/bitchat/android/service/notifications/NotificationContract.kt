package com.bitchat.android.service.notifications

/**
 * Channels, IDs, group keys, actions and extras of the notifications. Notifications that are posted
 * already, and their intents, outlive an update of the app: no value here may change.
 */
internal object NotificationContract {
    val DM_CHANNEL_ID = AppNotificationChannel.DirectMessages.id
    val GEOHASH_CHANNEL_ID = AppNotificationChannel.Geohash.id
    val CREW_CHECK_IN_CHANNEL_ID = AppNotificationChannel.CrewCheckIns.id
    val PLACE_FEED_CHANNEL_ID = AppNotificationChannel.PlaceFeed.id

    const val GROUP_KEY_DM = "bitchat_dm_group"
    const val GROUP_KEY_GEOHASH = "bitchat_geohash_group"

    const val NOTIFICATION_REQUEST_CODE = 1000
    const val GEOHASH_NOTIFICATION_REQUEST_CODE = 2000
    const val GROUP_INVITE_NOTIFICATION_REQUEST_CODE = 5000
    const val CREW_CHECK_IN_NOTIFICATION_REQUEST_CODE = 6000
    const val GROUP_EVENT_NOTIFICATION_REQUEST_CODE = 8000
    const val FAVORITE_NOTIFICATION_REQUEST_CODE = 9000
    const val PLACE_FEED_NOTIFICATION_REQUEST_CODE = 9500
    const val REPLY_NOT_SENT_NOTIFICATION_REQUEST_CODE = 9700

    const val SUMMARY_NOTIFICATION_ID = 999
    const val GEOHASH_SUMMARY_NOTIFICATION_ID = 998
    const val PLACE_FEED_NOTIFICATION_ID = 4001
    const val MESH_MENTION_NOTIFICATION_ID = 4000 // Different from DM and geohash IDs

    /** Stands for all mesh mentions where conversations have their ID. */
    const val MESH_MENTIONS_KEY = "mesh_mentions"

    // Intent extras for notification handling
    const val EXTRA_OPEN_PRIVATE_CHAT = "open_private_chat"
    const val EXTRA_OPEN_GEOHASH_CHAT = "open_geohash_chat"
    const val EXTRA_OPEN_CREW_RADAR = "open_crew_radar"
    const val EXTRA_OPEN_PLACE_FEED = "open_place_feed"
    const val EXTRA_PEER_ID = "peer_id"
    const val EXTRA_SENDER_NICKNAME = "sender_nickname"
    const val EXTRA_GEOHASH = "geohash"
    const val ACTION_REPLY_TO_CONVERSATION =
        "com.bitchat.android.action.REPLY_TO_CONVERSATION"
    const val ACTION_MARK_CONVERSATION_READ =
        "com.bitchat.android.action.MARK_CONVERSATION_READ"
    const val KEY_TEXT_REPLY = "conversation_reply_text"

    fun groupInviteNotificationId(conversationID: String): Int =
        "group_invite:$conversationID".hashCode()

    fun groupAdminNotificationId(conversationID: String): Int =
        "group_admin:$conversationID".hashCode()

    fun groupRemovedNotificationId(conversationID: String): Int =
        "group_removed:$conversationID".hashCode()

    fun favoriteNotificationId(conversationID: String): Int =
        "favorite:$conversationID".hashCode()

    /** Shared by the check-ins of a group, so that they can be found and cleared together. */
    fun crewCheckInNotificationTag(conversationID: String): String =
        "crew_checkin:${conversationID.hashCode()}"

    /** One for each member, so that a check-in replaces only what the same member sent before. */
    fun crewCheckInNotificationId(memberFingerprint: String): Int =
        memberFingerprint.lowercase().hashCode()

    fun geohashNotificationId(geohash: String): Int = 3000 + geohash.hashCode()
}
