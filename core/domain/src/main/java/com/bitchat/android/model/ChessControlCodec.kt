package com.bitchat.android.model

/** Chess packets travel as ordinary private text and must stay out of the chat timeline. */
object ChessControlCodec {
    const val PREFIX = "[BCCHESS:v1]"

    fun isChessWireMessage(content: String): Boolean = content.trim().startsWith(PREFIX)

    fun isChessWireMessage(message: BitchatMessage): Boolean = isChessWireMessage(message.content)
}
