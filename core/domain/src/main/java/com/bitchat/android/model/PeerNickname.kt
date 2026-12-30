package com.bitchat.android.model

/**
 * Names other people chose for themselves. They are cleaned where they arrive, so that everything
 * that shows or stores one can rely on it being there.
 */
object PeerNickname {
    /** [raw] without surrounding whitespace, or null if there would be nothing to see. */
    fun clean(raw: String?): String? =
        raw?.trim()?.takeIf { name -> name.codePoints().anyMatch(::isVisible) }

    /** The name to use for a peer, made up from their ID if they gave none, as iOS does. */
    fun orAnonymous(raw: String?, peerID: String): String =
        clean(raw) ?: "anon${peerID.take(4)}"

    private fun isVisible(codePoint: Int): Boolean =
        !Character.isWhitespace(codePoint) &&
            !Character.isSpaceChar(codePoint) &&
            !Character.isISOControl(codePoint) &&
            Character.getType(codePoint) != Character.FORMAT.toInt()
}
