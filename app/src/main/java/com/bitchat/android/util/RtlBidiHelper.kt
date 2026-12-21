package com.bitchat.android.util

/**
 * Unicode bidirectional (BiDi) formatting helpers for RTL locales (issues #679, #693).
 * Wraps LTR tokens such as `@nicknames`, `#geohashes`, and URLs in Unicode
 * Left-to-Right Isolate (`U+2066` ... `U+2069`) so they render cleanly inside
 * Arabic, Hebrew, or Persian chat messages without scrambling punctuation.
 */
object RtlBidiHelper {

    private const val LRI: Char = '\u2066'
    private const val FSI: Char = '\u2068'
    private const val PDI: Char = '\u2069'

    /** Wraps a single LTR token in Unicode LRI/PDI isolates. */
    fun isolateLtr(token: String): String {
        if (token.isEmpty()) return token
        return "$LRI$token$PDI"
    }

    /**
     * Keeps a value such as `274 m` together in the direction of its own first letter, so it
     * reads right both untranslated and in a translation with a right-to-left unit.
     */
    fun isolate(value: String): String = if (value.isEmpty()) value else "$FSI$value$PDI"
}
