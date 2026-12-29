package com.bitchat.android.model

import java.text.BreakIterator

/** The message a reply quotes: who wrote it and a one-line preview of what they said. */
data class ReplyTarget(val messageID: String, val sender: String, val snippet: String)

/** A received reply, split into the quote it carries and what its author wrote. */
data class ParsedReply(val quotedSender: String, val quotedSnippet: String, val body: String)

/**
 * Wire format for quoted replies, shared with iOS `MessageInteractionCodec.encodeReply` and
 * `parseReply`.
 *
 * A reply is ordinary message text whose first line quotes the message it answers:
 *
 * ```
 * > @alice: are we still meeting at the station?
 * yes, five minutes
 * ```
 *
 * There is no ID on the wire, so a client that does not know the format still shows readable
 * text, and finding the quoted message is a search by sender and snippet. Every transport carries
 * it unchanged.
 */
object MessageReplyCodec {
    /** Longest snippet, counted as Swift counts characters. */
    const val MAX_SNIPPET_LENGTH = 80

    private const val PREFIX = "> @"
    private const val SEPARATOR = ": "
    private const val ELLIPSIS = "…"

    /**
     * [body] with a quote of [target] in front, exactly as iOS writes it. A sender or snippet that
     * cleans up to nothing leaves just the body, as on iOS.
     */
    fun encode(target: ReplyTarget, body: String): String {
        val sender = cleanSender(target.sender)
        val snippet = boundedSnippet(target.snippet)
        val cleanBody = SwiftText.trimWhitespaceAndNewlines(body)
        if (sender.isEmpty() || snippet.isEmpty()) return cleanBody
        return "$PREFIX$sender$SEPARATOR$snippet\n$cleanBody"
    }

    /**
     * Like [encode], but shortens the snippet until the reply fits in [maxUtf8Bytes]. When even a
     * one-character snippet does not fit, the quote is dropped so the body still goes out. A body
     * that is too long on its own is returned quoted in full: it fails the same way without one.
     */
    fun encode(target: ReplyTarget, body: String, maxUtf8Bytes: Int): String {
        val full = encode(target, body)
        if (utf8Size(full) <= maxUtf8Bytes) return full
        val cleanBody = SwiftText.trimWhitespaceAndNewlines(body)
        if (utf8Size(cleanBody) > maxUtf8Bytes) return full

        val characters = characters(boundedSnippet(target.snippet).removeSuffix(ELLIPSIS))
        for (keep in characters.size - 1 downTo 1) {
            val shorter = characters.subList(0, keep).joinToString("") + ELLIPSIS
            val candidate = encode(target.copy(snippet = shorter), body)
            if (utf8Size(candidate) <= maxUtf8Bytes) return candidate
        }
        return cleanBody
    }

    /** The reply in [content], or null when it is plain text. Mirrors iOS `parseReply`. */
    fun parse(content: String): ParsedReply? {
        if (!content.startsWith(PREFIX)) return null
        val newline = firstLineFeed(content)
        if (newline < 0) return null
        val header = content.substring(PREFIX.length, newline)
        val colon = header.indexOf(SEPARATOR)
        if (colon < 0) return null
        val sender = SwiftText.trimWhitespaces(header.substring(0, colon))
        val snippet = SwiftText.trimWhitespaces(header.substring(colon + SEPARATOR.length))
        val body = SwiftText.trimWhitespaceAndNewlines(content.substring(newline + 1))
        if (sender.isEmpty() || snippet.isEmpty() || body.isEmpty()) return null
        return ParsedReply(sender, snippet, body)
    }

    /** What the author of [content] wrote, without the quote of a reply. */
    fun bodyOf(content: String): String = parse(content)?.body ?: content

    /**
     * A one-line snippet of a message whose preview text is [preview]: line breaks become spaces,
     * and text longer than [MAX_SNIPPET_LENGTH] is cut with an ellipsis.
     */
    fun snippet(preview: String): String = boundedSnippet(singleLine(preview))

    /**
     * Whether a quoted [snippet] can refer to a message shown as [preview] that holds [rawBody].
     * Mirrors iOS `matchesQuotedSnippet`: a cut snippet matches without its ellipsis, ignoring
     * case.
     */
    fun matchesSnippet(snippet: String, preview: String, rawBody: String?): Boolean {
        val needle = snippet.removeSuffix(ELLIPSIS)
        if (needle.isEmpty()) return false
        return preview.contains(needle, ignoreCase = true) ||
            rawBody?.let { bodyOf(it).contains(needle, ignoreCase = true) } == true
    }

    /** iOS `formattedPreview` for text: line breaks become spaces, then the ends are trimmed. */
    fun singleLine(text: String): String {
        val collapsed = if (text.contains('\n') || text.contains('\r')) {
            text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
        } else {
            text
        }
        return SwiftText.trimWhitespaceAndNewlines(collapsed)
    }

    /** The first line break that is not the second half of `\r\n`, which Swift keeps as one. */
    private fun firstLineFeed(content: String): Int {
        var index = content.indexOf('\n')
        while (index > 0 && content[index - 1] == '\r') {
            index = content.indexOf('\n', index + 1)
        }
        return index
    }

    private fun cleanSender(raw: String): String {
        var sender = raw.replace("\r\n", "").replace("\n", "").replace("\r", "")
        sender = SwiftText.trimWhitespaceAndNewlines(sender)
        while (sender.contains(SEPARATOR)) sender = sender.replace(SEPARATOR, " ")
        while (sender.startsWith("> ")) sender = SwiftText.trimWhitespaces(sender.substring(2))
        return SwiftText.trimWhitespaceAndNewlines(sender)
    }

    /** iOS `makeSnippet` once the preview is known: at most [MAX_SNIPPET_LENGTH] characters. */
    private fun boundedSnippet(preview: String): String {
        val text = singleLine(preview)
        val characters = characters(text)
        if (characters.size <= MAX_SNIPPET_LENGTH) return text
        return characters.subList(0, MAX_SNIPPET_LENGTH - 1).joinToString("") + ELLIPSIS
    }

    /** User-perceived characters, which is what Swift's `String.count` counts. */
    private fun characters(text: String): List<String> {
        val iterator = BreakIterator.getCharacterInstance().apply { setText(text) }
        val result = ArrayList<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            result += text.substring(start, end)
            start = end
            end = iterator.next()
        }
        return result
    }

    private fun utf8Size(text: String): Int = text.toByteArray(Charsets.UTF_8).size
}
