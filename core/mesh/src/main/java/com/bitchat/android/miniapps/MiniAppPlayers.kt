package com.bitchat.android.miniapps

import com.bitchat.android.groups.concat
import com.bitchat.android.groups.sha256
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString

/**
 * Names people inside a session. An app never learns a fingerprint, and the same person has another ID
 * in every session, so no app can recognize anyone across sessions.
 */
object MiniAppPlayers {
    const val ID_BYTES = 8
    private val DOMAIN = "bitchat-app-player-v1".toByteArray()

    fun id(sessionID: ByteArray, fingerprint: String): PlayerID {
        val key = requireNotNull(fingerprint.dataFromHexString()) { "fingerprint is not hex" }
        return hex(sha256(concat(DOMAIN, sessionID, key)).copyOf(ID_BYTES))
    }

    internal fun hex(bytes: ByteArray): PlayerID = bytes.hexEncodedString()

    internal fun bytes(player: PlayerID): ByteArray =
        requireNotNull(player.dataFromHexString()?.takeIf { it.size == ID_BYTES }) { "not a player ID" }
}
