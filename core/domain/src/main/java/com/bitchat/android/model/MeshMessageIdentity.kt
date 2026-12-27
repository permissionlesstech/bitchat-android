package com.bitchat.android.model

import com.bitchat.android.util.toHexString
import java.security.MessageDigest

/**
 * Content-derived identity for public mesh messages.
 *
 * The mesh wire carries no message ID for public broadcasts, so every device recomputes the same
 * one from the signed wire fields. Must match iOS `MeshMessageIdentity` byte for byte, including
 * which whitespace is trimmed: reactions name their target by it.
 */
object MeshMessageIdentity {
    private const val ID_LENGTH = 32

    fun stableID(senderIDHex: String, timestampMs: Long, content: String): String {
        val input = senderIDHex.lowercaseAscii() + "|" + timestampMs.toString() + "|" + SwiftText.trimWhitespaceAndNewlines(content)
        return MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .toHexString()
            .take(ID_LENGTH)
    }
}
