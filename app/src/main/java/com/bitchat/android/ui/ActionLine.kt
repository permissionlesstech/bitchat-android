package com.bitchat.android.ui

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType

private const val MAX_ACTION_LENGTH = 200

/**
 * The narration in an IRC-style action such as `* alice gives bob a warm hug 🫂 *`, which `/hug`
 * and `/slap` send as an ordinary message; null for any other message.
 *
 * An action is drawn without its sender's name line, so it only counts as one when it names its
 * own sender first. Anything else in asterisks stays a bubble: nobody can write a line that reads
 * as if somebody else, or the app itself, had said it.
 */
internal fun actionLineOf(message: BitchatMessage): String? {
    if (message.type != BitchatMessageType.Message || message.sender == "system") return null
    val content = message.content
    if (content.length !in 5..MAX_ACTION_LENGTH || '\n' in content) return null
    if (!content.startsWith("* ") || !content.endsWith(" *")) return null
    val action = content.substring(2, content.length - 2).trim()
    // iOS puts the emoji first: `* 🫂 alice hugs bob *`.
    val words = action.dropWhile { !it.isLetterOrDigit() && it != '_' }
    val (name, _) = splitSuffix(message.sender)
    if (name.isBlank() || !words.startsWith("$name ")) return null
    return action
}
