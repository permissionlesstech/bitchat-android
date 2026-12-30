package com.bitchat.android.model

/** Chess packets travel as ordinary private text and must stay out of the chat timeline. */
object ChessControlCodec {
    const val PREFIX = "[BCCHESS:v1]"
    private val challengeKind = Regex(""""t"\s*:\s*"(invite|rematch)"""")

    fun isChessWireMessage(content: String): Boolean = content.trim().startsWith(PREFIX)

    fun isChessWireMessage(message: BitchatMessage): Boolean = isChessWireMessage(message.content)

    /** Invites and rematches should still notify; move packets stay silent. */
    fun isChessChallenge(content: String): Boolean {
        val trimmed = content.trim()
        if (!trimmed.startsWith(PREFIX)) return false
        return challengeKind.containsMatchIn(trimmed.substring(PREFIX.length))
    }

    fun isChessChallenge(message: BitchatMessage): Boolean = isChessChallenge(message.content)

    fun isSilentChessPacket(message: BitchatMessage): Boolean =
        isChessWireMessage(message) && !isChessChallenge(message)
}
