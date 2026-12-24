package com.bitchat.android.chat.command

import com.bitchat.android.chat.splitSuffix
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType

private const val MAX_ACTION_LENGTH = 200

/** What can follow the sender's name, and the emoji iOS puts before it. */
private val ACTIONS = listOf(
    "" to Regex("""gives \S+ a warm hug 🫂"""),
    "" to Regex("""slaps \S+ around a bit with a large trout 🐟"""),
    "🫂 " to Regex("""hugs \S+"""),
    "🐟 " to Regex("""slaps \S+ around a bit with a large trout""")
)

/**
 * The narration in an IRC-style action such as `* alice gives bob a warm hug 🫂 *`, which `/hug`
 * and `/slap` send as an ordinary message; null for any other message.
 *
 * An action is drawn without its sender's name line, like an announcement of the app. So only
 * the exact sentences of those commands count, with their own sender's name in front. Anything
 * else in asterisks stays a bubble: somebody who calls themselves Tor cannot write a line that
 * reads as if the app had said it.
 */
internal fun actionLineOf(message: BitchatMessage): String? {
    if (message.type != BitchatMessageType.Message || message.isAppNotice) return null
    val content = message.content
    if (content.length !in 5..MAX_ACTION_LENGTH || '\n' in content) return null
    if (!content.startsWith("* ") || !content.endsWith(" *")) return null
    val action = content.substring(2, content.length - 2).trim()
    val (name, _) = splitSuffix(message.sender)
    if (name.isBlank()) return null
    return action.takeIf {
        ACTIONS.any { (emoji, words) ->
            action.startsWith("$emoji$name ") &&
                words.matches(action.substring(emoji.length + name.length + 1))
        }
    }
}
