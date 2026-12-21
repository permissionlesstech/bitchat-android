package com.bitchat.android.service.notifications

import com.bitchat.android.model.MessageReplyCodec

/**
 * Classifies whether an incoming public mesh or geohash message warrants alerting the current user
 * because it directly replies to one of their messages or mentions them by `@nickname`.
 */
internal enum class ChannelAttention {
    NONE,
    MENTION,
    REPLY
}

internal object ChannelNotificationMatcher {
    private val mentionPattern =
        Regex("(?<![\\p{L}0-9_])@([\\p{L}0-9_]+)(?:#([0-9a-fA-F]{4}))?(?![\\p{L}0-9_-])")

    fun classify(
        content: String,
        myNickname: String,
        myPubkeySuffix: String? = null
    ): ChannelAttention {
        val trimmedNick = myNickname.trim()
        if (trimmedNick.isEmpty()) return ChannelAttention.NONE

        val normalizedSuffix = myPubkeySuffix
            ?.trim()
            ?.takeLast(4)
            ?.takeIf { it.length == 4 }

        val parsedReply = MessageReplyCodec.parse(content)
        if (parsedReply != null && matchesIdentity(parsedReply.quotedSender, trimmedNick, normalizedSuffix)) {
            return ChannelAttention.REPLY
        }

        val body = parsedReply?.body ?: content
        if (body.indexOf('@') < 0) return ChannelAttention.NONE
        val mentioned = mentionPattern.findAll(body).any { match ->
            val name = match.groupValues[1]
            val suffix = match.groupValues.getOrNull(2)?.takeIf(String::isNotEmpty)
            name.equals(trimmedNick, ignoreCase = true) &&
                (suffix == null || normalizedSuffix == null || suffix.equals(normalizedSuffix, ignoreCase = true))
        }
        return if (mentioned) ChannelAttention.MENTION else ChannelAttention.NONE
    }

    private fun matchesIdentity(
        candidate: String,
        myNickname: String,
        myPubkeySuffix: String?
    ): Boolean {
        val cleaned = candidate.trim().removePrefix("@")
        if (cleaned.isEmpty()) return false
        val hashIndex = cleaned.lastIndexOf('#')
        if (hashIndex > 0) {
            val name = cleaned.substring(0, hashIndex)
            val suffix = cleaned.substring(hashIndex + 1)
            if (!name.equals(myNickname, ignoreCase = true)) return false
            return myPubkeySuffix == null || suffix.equals(myPubkeySuffix, ignoreCase = true)
        }
        return cleaned.equals(myNickname, ignoreCase = true)
    }
}
