package com.bitchat.android.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.bitchat.android.core.ui.component.text.ROUNDED_HIGHLIGHT_TAG
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.util.RtlBidiHelper
import java.text.SimpleDateFormat
import java.util.Locale
import com.bitchat.android.chat.splitSuffix
import com.bitchat.android.model.PeerIdentity

private val HASHTAG_TOKEN_REGEX = Regex("#([a-zA-Z0-9_]+)")
private const val EMAIL_LOCAL_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_%+"
private const val URL_TRAILING_PUNCTUATION = ".,;:!?'\""

/**
 * Append the timestamp (and optional PoW difficulty) directly after the message body so it
 * trails the final words rather than occupying its own column.
 *
 * Deliberately carries no click annotation: the timestamp is decoration, and making it
 * tappable would create dead zones inside the message body.
 */
private fun appendTimestampText(
    builder: AnnotatedString.Builder,
    message: BitchatMessage,
    timeFormatter: SimpleDateFormat
) {
    builder.append("  ")
    builder.append(timeFormatter.format(message.timestamp))
    message.powDifficulty?.takeIf { it > 0 }?.let { bits ->
        builder.append(" ⛨${bits}b")
    }
}

private fun appendBodyTimestamp(
    builder: AnnotatedString.Builder,
    message: BitchatMessage,
    palette: PaperPalette,
    timeFormatter: SimpleDateFormat,
) {
    builder.pushStyle(
        SpanStyle(
            color = palette.inkFaint,
            fontSize = ChatVisualTokens.SystemTimeFontSize,
            fontWeight = FontWeight.Normal,
        )
    )
    appendTimestampText(builder, message, timeFormatter)
    builder.pop()
}

/**
 * Build the message body: neutral text with mention/URL/geohash accents, followed by an optional
 * inline trailing timestamp.
 *
 * Body text is intentionally neutral rather than peer-colored. Colour is reserved for
 * `@names`, which is what makes a busy channel scannable.
 */
fun formatTextMessageBody(
    message: BitchatMessage,
    currentUserNickname: String,
    palette: PaperPalette,
    contentColor: Color,
    linkColor: Color,
    mentionPeerIdentities: Map<String, PeerIdentity> = emptyMap(),
    timeFormatter: SimpleDateFormat = SimpleDateFormat(CHAT_TIMESTAMP_PATTERN, Locale.getDefault()),
    includeTimestamp: Boolean = true,
    /**
     * True when the body sits on the user's own solid bubble. Peer hues have too little contrast
     * on filled self bubbles, so mentions render in the content colour without a background chip.
     */
    onInk: Boolean = false,
): AnnotatedString {
    val builder = AnnotatedString.Builder()

    appendIOSFormattedContent(
        builder = builder,
        content = message.content,
        currentUserNickname = currentUserNickname,
        palette = palette,
        contentColor = contentColor,
        linkColor = linkColor,
        mentionPeerIdentities = mentionPeerIdentities,
        onInk = onInk,
    )

    if (includeTimestamp) {
        appendBodyTimestamp(builder, message, palette, timeFormatter)
    }
    return builder.toAnnotatedString()
}

/**
 * iOS-style content formatting with proper hashtag and mention handling.
 *
 * Redesign notes:
 *  - Plain text renders in Material `onSurface`; colour is reserved for `@mentions`,
 *    links and geohashes.
 *  - Mentions get a tinted background chip so they read as a distinct token inside a sentence.
 *    The chip is tinted by *the mentioned peer's* colour, not the sender's, so `@alice` looks
 *    the same everywhere she is referenced.
 *  - Neither "self" nor "you were mentioned" bolds the whole body any more. Bolding entire
 *    paragraphs was the single biggest source of visual noise in the old layout; the mention
 *    chip carries that emphasis instead.
 */
private fun appendIOSFormattedContent(
    builder: AnnotatedString.Builder,
    content: String,
    currentUserNickname: String,
    palette: PaperPalette,
    contentColor: Color,
    linkColor: Color,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    onInk: Boolean = false,
) {
    // Sizes are inherited from the text style, so the same spans serve the sans Soft Paper
    // transcript and the mono Matrix one.
    val plainStyle = SpanStyle(
        color = contentColor,
        fontWeight = FontWeight.Normal
    )
    // Plain sentences are the common case. Compiling a hashtag pattern and
    // running the URL detector on them dominated row formatting.
    if (content.indexOf('@') < 0 && content.indexOf('#') < 0 &&
        content.indexOf('.') < 0 && content.indexOf(':') < 0
    ) {
        if (content.isNotEmpty()) {
            builder.pushStyle(plainStyle)
            builder.append(content)
            builder.pop()
        }
        return
    }

    val hashtagMatches = HASHTAG_TOKEN_REGEX.findAll(content).toList()
    val mentionMatches = MENTION_TOKEN_REGEX.findAll(content).toList()
    
    // Combine and sort matches, but exclude hashtags that overlap with mentions
    val mentionRanges = mentionMatches.map { it.range }
    fun overlapsMention(range: IntRange): Boolean {
        return mentionRanges.any { mentionRange ->
            range.first < mentionRange.last && range.last > mentionRange.first
        }
    }
    
    val allMatches = mutableListOf<Pair<IntRange, String>>()
    
    // Add hashtag matches that don't overlap with mentions
    for (match in hashtagMatches) {
        if (!overlapsMention(match.range)) {
            allMatches.add(match.range to "hashtag")
        }
    }
    
    // Add mention matches that are not the domain half of an email address.
    for (match in mentionMatches) {
        val before = content.getOrNull(match.range.first - 1)
        if (before != null && before in EMAIL_LOCAL_CHARS) continue
        allMatches.add(match.range to "mention")
    }

    // Add standalone geohash matches (e.g., "#9q") that are not part of another word
    // We use MessageSpecialParser to find exact ranges; then merge with existing ranges avoiding overlaps
    val geoMatches = MessageSpecialParser.findStandaloneGeohashes(content)
    for (gm in geoMatches) {
        val range = gm.start until gm.endExclusive
        if (!overlapsMention(range)) {
            allMatches.add(range to "geohash")
        }
    }

    // Add URL matches (http/https/www/bare domains). Exclude overlaps with mentions.
    val urlMatches = MessageSpecialParser.findUrls(content)
    for (um in urlMatches) {
        val range = um.start until um.endExclusive
        if (!overlapsMention(range)) {
            allMatches.add(range to "url")
        }
    }

    // Remove generic hashtag matches that overlap with detected geohash ranges to avoid duplicate rendering
    fun rangesOverlap(a: IntRange, b: IntRange): Boolean {
        return a.first < b.last && a.last > b.first
    }
    val urlRanges = allMatches.filter { it.second == "url" }.map { it.first }
    val geoRanges = allMatches.filter { it.second == "geohash" }.map { it.first }
    if (geoRanges.isNotEmpty() || urlRanges.isNotEmpty()) {
        val iterator = allMatches.listIterator()
        while (iterator.hasNext()) {
            val (range, type) = iterator.next()
            // Remove generic hashtags that overlap with geohashes or URLs, and geohashes that overlap with URLs
            val overlapsGeo = geoRanges.any { rangesOverlap(range, it) }
            val overlapsUrl = urlRanges.any { rangesOverlap(range, it) }
            if ((type == "hashtag" && (overlapsGeo || overlapsUrl)) || (type == "geohash" && overlapsUrl)) iterator.remove()
        }
    }
    
    allMatches.sortBy { it.first.first }

    val linkStyle = SpanStyle(
        color = linkColor,
        fontWeight = FontWeight.Medium,
        textDecoration = TextDecoration.Underline
    )

    var lastEnd = 0

    for ((range, type) in allMatches) {
        // Add text before match
        if (lastEnd < range.first) {
            val beforeText = content.substring(lastEnd, range.first)
            if (beforeText.isNotEmpty()) {
                builder.pushStyle(plainStyle)
                builder.append(beforeText)
                builder.pop()
            }
        }
        
        // Add styled match
        val matchText = content.substring(range.first, range.last + 1)
        when (type) {
            "mention" -> {
                // iOS-style mention with hashtag suffix support
                val mentionWithoutAt = matchText.removePrefix("@")
                val (mBase, mSuffix) = splitSuffix(mentionWithoutAt)

                // Mentions targeting you are the one thing worth shouting about.
                val isMentionToMe = mBase == currentUserNickname
                val mentionColor = if (onInk) {
                    contentColor
                } else if (isMentionToMe) {
                    palette.accentOrange
                } else {
                    colorForMention(
                        mention = mentionWithoutAt,
                        mentionPeerIdentities = mentionPeerIdentities,
                        palette = palette,
                    )
                }
                val chipAlpha = if (isMentionToMe) MENTION_CHIP_ALPHA_SELF else MENTION_CHIP_ALPHA
                val mentionWeight = if (isMentionToMe || onInk) FontWeight.Bold else FontWeight.SemiBold

                // Coloured text only, except a mention of you, which gets a soft rounded
                // background. Not on solid ink bubbles, where it would be a grey box.
                val displayBase = "@${truncateNickname(mBase)}"
                val isolated = RtlBidiHelper.isolateLtr(displayBase + mSuffix)
                val tokenStart = builder.length + 1
                builder.append(isolated)
                val tokenEnd = builder.length - 1
                val baseEnd = tokenStart + displayBase.length

                if (isMentionToMe && !onInk) {
                    builder.addStringAnnotation(
                        tag = ROUNDED_HIGHLIGHT_TAG,
                        annotation = mentionColor.copy(alpha = chipAlpha).value.toString(),
                        start = tokenStart,
                        end = tokenEnd
                    )
                }
                builder.addStyle(
                    SpanStyle(
                        color = mentionColor,
                        fontWeight = mentionWeight
                    ),
                    start = tokenStart,
                    end = baseEnd
                )

                // Hashtag suffix in lighter color
                if (mSuffix.isNotEmpty()) {
                    builder.addStyle(
                        SpanStyle(
                            color = mentionColor.copy(alpha = SUFFIX_ALPHA),
                            fontWeight = mentionWeight
                        ),
                        start = baseEnd,
                        end = tokenEnd
                    )
                }
            }
            "hashtag" -> {
                // Render general hashtags like normal content
                builder.pushStyle(plainStyle)
                builder.append(RtlBidiHelper.isolateLtr(matchText))
                builder.pop()
            }
            else -> {
                if (type == "geohash") {
                    // Style geohash as a link and add click annotation
                    builder.pushStyle(linkStyle)
                    val isolated = RtlBidiHelper.isolateLtr(matchText)
                    val start = builder.length + 1
                    builder.append(isolated)
                    val end = builder.length - 1
                    val geohash = matchText.removePrefix("#").lowercase()
                    builder.addStringAnnotation(
                        tag = "geohash_click",
                        annotation = geohash,
                        start = start,
                        end = end
                    )
                    builder.pop()
                } else if (type == "url") {
                    // Keep wrapping punctuation outside the LTR isolate and link style,
                    // while preserving balanced delimiters inside URLs (e.g. Wikipedia paths).
                    val (linkText, trailing) = splitTrailingUrlPunctuation(matchText)
                    if (linkText.isEmpty()) {
                        builder.pushStyle(plainStyle)
                        builder.append(matchText)
                        builder.pop()
                    } else {
                        builder.pushStyle(linkStyle)
                        val isolated = RtlBidiHelper.isolateLtr(linkText)
                        val start = builder.length + 1
                        builder.append(isolated)
                        val end = builder.length - 1
                        builder.addStringAnnotation(
                            tag = "url_click",
                            annotation = linkText,
                            start = start,
                            end = end
                        )
                        builder.pop()
                        if (trailing.isNotEmpty()) {
                            builder.pushStyle(plainStyle)
                            builder.append(trailing)
                            builder.pop()
                        }
                    }
                } else {
                    // Fallback: treat as normal text
                    builder.pushStyle(plainStyle)
                    builder.append(matchText)
                    builder.pop()
                }
            }
        }
        
        lastEnd = range.last + 1
    }
    
    // Add remaining text
    if (lastEnd < content.length) {
        val remainingText = content.substring(lastEnd)
        builder.pushStyle(plainStyle)
        builder.append(remainingText)
        builder.pop()
    }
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
