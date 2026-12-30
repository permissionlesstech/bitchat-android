package com.bitchat.android.ui.message


private val HASHTAG_TOKEN_REGEX = Regex("#([a-zA-Z0-9_]+)")
private const val EMAIL_LOCAL_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_%+"
private const val URL_TRAILING_PUNCTUATION = ".,;:!?'\""

/** A part of a message that is not plain text: a name, a tag, a place or a link. */
internal class BodyToken(val range: IntRange, val kind: Kind) {
    enum class Kind { Mention, Hashtag, Geohash, Url }
}

/** The tokens in [content], in the order they are read. */
internal fun findBodyTokens(content: String): List<BodyToken> {
    val names = MENTION_TOKEN_REGEX.findAll(content).map { it.range }.toList()
    val hashtags = HASHTAG_TOKEN_REGEX.findAll(content).map { it.range }.toList()
        .filterNot { it.overlapsAny(names) }
    // Standalone geohashes (e.g., "#9q") that are not part of another word.
    val geohashes = MessageSpecialParser.findStandaloneGeohashes(content)
        .map { it.start until it.endExclusive }
        .filterNot { it.overlapsAny(names) }
    // http/https/www/bare domains.
    val urls = MessageSpecialParser.findUrls(content)
        .map { it.start until it.endExclusive }
        .filterNot { it.overlapsAny(names) }

    // A place or a link goes before a generic hashtag, and a link before a place.
    val tokens = hashtags.filterNot { it.overlapsAny(geohashes) || it.overlapsAny(urls) }
        .map { BodyToken(it, BodyToken.Kind.Hashtag) } +
        names.filterNot { isEmailDomain(content, it) }.map { BodyToken(it, BodyToken.Kind.Mention) } +
        geohashes.filterNot { it.overlapsAny(urls) }.map { BodyToken(it, BodyToken.Kind.Geohash) } +
        urls.map { BodyToken(it, BodyToken.Kind.Url) }
    return tokens.sortedBy { it.range.first }
}

private fun IntRange.overlapsAny(others: List<IntRange>): Boolean =
    others.any { first < it.last && last > it.first }

/** Whether what looks like a mention is the domain half of an email address. */
private fun isEmailDomain(content: String, mention: IntRange): Boolean {
    val before = content.getOrNull(mention.first - 1)
    return before != null && before in EMAIL_LOCAL_CHARS
}

internal fun splitTrailingUrlPunctuation(url: String): Pair<String, String> {
    var end = url.length
    while (end > 0) {
        val last = url[end - 1]
        val shouldTrim = when (last) {
            in URL_TRAILING_PUNCTUATION -> true
            ')' -> countChar(url, ')', end) > countChar(url, '(', end)
            ']' -> countChar(url, ']', end) > countChar(url, '[', end)
            '}' -> countChar(url, '}', end) > countChar(url, '{', end)
            else -> false
        }
        if (!shouldTrim) break
        end--
    }
    return url.substring(0, end) to url.substring(end)
}

private fun countChar(text: String, target: Char, endExclusive: Int): Int {
    var count = 0
    for (i in 0 until endExclusive) {
        if (text[i] == target) count++
    }
    return count
}
