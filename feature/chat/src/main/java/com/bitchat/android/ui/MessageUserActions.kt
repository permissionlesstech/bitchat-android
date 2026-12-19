package com.bitchat.android.ui

import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.model.BitchatMessage

/**
 * What can be done about the author of [message], or about [nickname] when there is none, from
 * the public timeline on screen. [openPrivateChat] shows the chat a private message starts.
 */
internal class MessageUserActions(
    private val state: ChatState,
    private val mesh: ChatSessionMesh,
    private val geohashSession: GeohashSession,
    private val messageSender: MessageSender,
    private val openPrivateChat: (peerID: String) -> Unit,
) {
    fun sendPrivateMessage(nickname: String, message: BitchatMessage?) {
        if (state.selectedLocationChannel.value is ChannelID.Location) {
            val senderPeerID = message?.senderPeerID
            if (senderPeerID?.startsWith("nostr:") == true) {
                geohashSession.startGeohashDMByShortId(senderPeerID.substring(6), openPrivateChat)
            } else {
                geohashSession.startGeohashDMByNickname(nickname, openPrivateChat)
            }
        } else {
            // Mesh chat
            val peerID = message?.senderPeerID
                ?: mesh.unified.getPeerNicknames().entries.find { it.value == nickname }?.key
            peerID?.let(openPrivateChat)
        }
    }

    fun block(nickname: String, message: BitchatMessage?) {
        if (state.selectedLocationChannel.value is ChannelID.Location) {
            // Block the exact sender key; nicknames are not unique
            geohashSession.blockUserInGeohash(nickname, message?.senderNostrPubkey)
        } else {
            // Regular mesh blocking
            messageSender.send("/block $nickname")
        }
    }
}
