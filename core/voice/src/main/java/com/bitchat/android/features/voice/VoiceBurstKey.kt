package com.bitchat.android.features.voice

/** Identifies one burst: who speaks, where, and which of their bursts it is. */
internal data class VoiceBurstKey(
    val peerID: String,
    val scope: LiveVoiceScope,
    val burstID: String,
    val groupConversationID: String? = null
) {
    /** Where the row lives, or null for the public timeline. */
    val privateConversationID: String?
        get() = when (scope) {
            LiveVoiceScope.PUBLIC_MESH -> null
            LiveVoiceScope.DIRECT_MESSAGE -> peerID
            LiveVoiceScope.GROUP -> groupConversationID
        }

    val fileSuffix: String
        get() = when (scope) {
            LiveVoiceScope.PUBLIC_MESH -> "mesh"
            LiveVoiceScope.DIRECT_MESSAGE -> "dm"
            LiveVoiceScope.GROUP -> requireNotNull(groupConversationID)
        }

    fun isInGroup(conversationID: String): Boolean =
        groupConversationID.equals(conversationID, ignoreCase = true)
}
