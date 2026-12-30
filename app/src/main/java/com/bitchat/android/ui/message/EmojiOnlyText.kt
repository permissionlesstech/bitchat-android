package com.bitchat.android.ui.message

import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import java.text.BreakIterator

/** Longer rows of emoji read as text and stay at its size. */
private const val MAX_LARGE_EMOJI = 6

/** The size for a message of nothing but a few emoji, or null for any other text. */
internal fun emojiOnlySize(text: String): TextUnit? = when (countOnlyEmoji(text)) {
    0 -> null
    1 -> 48.sp
    2, 3 -> 40.sp
    in 4..MAX_LARGE_EMOJI -> 32.sp
    else -> null
}

/** How many emoji [text] consists of, or 0 when it holds anything else. */
internal fun countOnlyEmoji(text: String): Int {
    val trimmed = text.trim()
    // The longest emoji, a family with skin tones, takes some 40 chars: no need to look further.
    if (trimmed.isEmpty() || trimmed.length > MAX_LARGE_EMOJI * 40) return 0
    val boundaries = BreakIterator.getCharacterInstance()
    boundaries.setText(trimmed)
    var count = 0
    var start = boundaries.first()
    var end = boundaries.next()
    while (end != BreakIterator.DONE) {
        val cluster = trimmed.substring(start, end)
        if (cluster.isNotBlank()) {
            if (!isEmoji(cluster)) return 0
            count++
        }
        start = end
        end = boundaries.next()
    }
    return count
}

private const val TEXT_STYLE = 0xFE0E
private const val EMOJI_STYLE = 0xFE0F
private const val KEYCAP = 0x20E3

/** Whether one user-perceived character is drawn as an emoji, not as a letter, digit or sign. */
private fun isEmoji(cluster: String): Boolean {
    val first = cluster.codePointAt(0)
    return when {
        cluster.codePoints().anyMatch { it == TEXT_STYLE } -> false
        // Pictures, flags and their modifiers.
        PICTURES.any { first in it } -> true
        // `1` followed by a keycap, and signs like the heart that ask for their emoji form.
        cluster.codePoints().anyMatch { it == KEYCAP || it == EMOJI_STYLE } -> true
        // Signs that are emoji without asking: watch, star, check mark, high voltage...
        else -> first in DEFAULT_EMOJI
    }
}

/**
 * Between these lie signs that phones draw as plain text: mahjong tiles, playing cards, alchemy,
 * letters in circles.
 */
private val PICTURES = listOf(
    0x1F1E6..0x1F1FF, 0x1F300..0x1F64F, 0x1F680..0x1F6FF, 0x1F7E0..0x1F7F0, 0x1F90C..0x1F9FF,
    0x1FA70..0x1FAFF
)

private val DEFAULT_EMOJI: Set<Int> = (
    listOf(
        0x231A, 0x231B, 0x23F0, 0x23F3, 0x25FD, 0x25FE, 0x2614, 0x2615, 0x267F, 0x2693, 0x26A1,
        0x26AA, 0x26AB, 0x26BD, 0x26BE, 0x26C4, 0x26C5, 0x26CE, 0x26D4, 0x26EA, 0x26F2, 0x26F3,
        0x26F5, 0x26FA, 0x26FD, 0x2705, 0x270A, 0x270B, 0x2728, 0x274C, 0x274E, 0x2753, 0x2754,
        0x2755, 0x2757, 0x2795, 0x2796, 0x2797, 0x27B0, 0x27BF, 0x2B1B, 0x2B1C, 0x2B50, 0x2B55
    ) + (0x23E9..0x23EC) + (0x2648..0x2653) +
        listOf(0x1F004, 0x1F0CF, 0x1F18E, 0x1F201, 0x1F21A, 0x1F22F, 0x1F250, 0x1F251) +
        (0x1F191..0x1F19A) + (0x1F232..0x1F236) + (0x1F238..0x1F23A)
).toSet()
