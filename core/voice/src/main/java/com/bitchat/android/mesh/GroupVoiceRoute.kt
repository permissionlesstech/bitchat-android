package com.bitchat.android.mesh

/** The group conversation a live voice frame was spoken into, and by whom. */
data class GroupVoiceRoute(
    val conversationID: String,
    val groupName: String,
    val senderNickname: String
)
