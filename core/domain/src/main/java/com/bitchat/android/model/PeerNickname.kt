package com.bitchat.android.model

import java.text.Normalizer
import java.util.Locale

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

    /** Split a name into base and a `#abcd` suffix if present (matches iOS splitSuffix exactly). */
    fun splitSuffix(name: String): Pair<String, String> {
        if (name.length < 5) return Pair(name, "")

        val suffix = name.takeLast(5)
        if (suffix.startsWith("#") && suffix.drop(1).all {
                it.isDigit() || it.lowercaseChar() in 'a'..'f'
            }
        ) {
            return Pair(name.dropLast(5), suffix)
        }

        return Pair(name, "")
    }

    /** Trim, case-fold, and NFC-normalize a nickname for collision comparisons. */
    fun canonical(name: String): String = Normalizer.normalize(
        Normalizer.normalize(name.trim(), Normalizer.Form.NFC).lowercase(Locale.ROOT),
        Normalizer.Form.NFC
    )

    /** Canonical base name with any trailing `#xxxx` suffix stripped. */
    fun canonicalBase(name: String): String = canonical(splitSuffix(name.trim()).first)

    private fun isVisible(codePoint: Int): Boolean =
        !Character.isWhitespace(codePoint) &&
            !Character.isSpaceChar(codePoint) &&
            !Character.isISOControl(codePoint) &&
            Character.getType(codePoint) != Character.FORMAT.toInt()
}
