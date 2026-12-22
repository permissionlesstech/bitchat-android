package com.bitchat.android.features.media.remote

import com.bitchat.android.model.BitchatFilePacket

/**
 * Sends private media to contacts that are not on the mesh, and to private groups, whose members
 * can be anywhere.
 */
interface InternetMediaSender {
    /**
     * Whether [peerID] is a contact that private messages reach over the internet, or a private
     * group we are in.
     */
    fun canReach(peerID: String): Boolean

    /** User-facing reason why [file] cannot go over the internet, or null if it can. */
    fun rejectionReason(file: BitchatFilePacket): String?

    /**
     * Sends [file] as the already stored message [messageID] and keeps that message's delivery
     * status current. Continues when the screen that started it goes away.
     */
    fun send(peerID: String, recipientNickname: String, messageID: String, file: BitchatFilePacket)

    /**
     * Returns true if the send was stopped before the recipient was told about the file, and false
     * if there was nothing left to stop.
     */
    fun cancel(messageID: String): Boolean
}
