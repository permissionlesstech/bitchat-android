package com.bitchat.android.chat.command

/**
 * Session callbacks required by [CommandProcessor] without coupling it to a ViewModel.
 */
interface CommandHost {
    fun sendGroupMessage(content: String, groupPeerID: String, onAccepted: (Boolean) -> Unit = {})
    fun handleGroupCommand(arguments: List<String>, onResult: (String) -> Unit)
    fun routePrivateMessage(content: String, peerID: String, recipientNickname: String, messageId: String)
    fun onOpenPrivateChat(peerID: String) {}
    /** Blocks a person under every known identity; returns false if that is not possible. */
    fun blockPerson(peerID: String): Boolean
    /** Lifts every block on a person; returns false if there was none. */
    fun unblockPerson(peerID: String): Boolean
    fun blockUserInGeohash(targetNickname: String, pubkeyHex: String? = null) {}
    fun groupCommandsMeshOnlyMessage(): String
}

/** Sends a public message a command wrote: its text, mentions, channel, time and result callback. */
typealias CommandMessageSender = (String, List<String>, String?, Long, (Boolean) -> Unit) -> Unit
