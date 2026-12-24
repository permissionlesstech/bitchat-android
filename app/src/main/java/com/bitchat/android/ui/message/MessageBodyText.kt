package com.bitchat.android.ui.message

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.bitchat.android.core.ui.component.text.ROUNDED_HIGHLIGHT_TAG
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.chat.truncateNickname
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.util.RtlBidiHelper
import java.text.SimpleDateFormat
import java.util.Locale
import com.bitchat.android.chat.splitSuffix
import com.bitchat.android.model.PeerIdentity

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

    MessageBodyWriter(
        builder = builder,
        currentUserNickname = currentUserNickname,
        palette = palette,
        contentColor = contentColor,
        linkColor = linkColor,
        mentionPeerIdentities = mentionPeerIdentities,
        onInk = onInk,
    ).append(message.content)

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
private class MessageBodyWriter(
    private val builder: AnnotatedString.Builder,
    private val currentUserNickname: String,
    private val palette: PaperPalette,
    private val contentColor: Color,
    linkColor: Color,
    private val mentionPeerIdentities: Map<String, PeerIdentity>,
    private val onInk: Boolean,
) {
    // Sizes are inherited from the text style, so the same spans serve the sans Soft Paper
    // transcript and the mono Matrix one.
    private val plainStyle = SpanStyle(
        color = contentColor,
        fontWeight = FontWeight.Normal
    )
    private val linkStyle = SpanStyle(
        color = linkColor,
        fontWeight = FontWeight.Medium,
        textDecoration = TextDecoration.Underline
    )

    fun append(content: String) {
        // Plain sentences are the common case. Compiling a hashtag pattern and
        // running the URL detector on them dominated row formatting.
        if (content.indexOf('@') < 0 && content.indexOf('#') < 0 &&
            content.indexOf('.') < 0 && content.indexOf(':') < 0
        ) {
            appendPlain(content)
            return
        }

        var lastEnd = 0
        for (token in findBodyTokens(content)) {
            val range = token.range
            if (lastEnd < range.first) appendPlain(content.substring(lastEnd, range.first))
            val text = content.substring(range.first, range.last + 1)
            when (token.kind) {
                BodyToken.Kind.Mention -> appendMentionToken(text)
                // Render general hashtags like normal content
                BodyToken.Kind.Hashtag -> appendPlain(RtlBidiHelper.isolateLtr(text))
                BodyToken.Kind.Geohash ->
                    appendLink(text, tag = "geohash_click", annotation = text.removePrefix("#").lowercase())
                BodyToken.Kind.Url -> appendUrl(text)
            }
            lastEnd = range.last + 1
        }
        if (lastEnd < content.length) appendPlain(content.substring(lastEnd))
    }

    private fun appendPlain(text: String) {
        if (text.isEmpty()) return
        builder.pushStyle(plainStyle)
        builder.append(text)
        builder.pop()
    }

    private fun appendMentionToken(text: String) {
        // iOS-style mention with hashtag suffix support
        val mentionWithoutAt = text.removePrefix("@")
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

    private fun appendUrl(text: String) {
        // Keep wrapping punctuation outside the LTR isolate and link style,
        // while preserving balanced delimiters inside URLs (e.g. Wikipedia paths).
        val (linkText, trailing) = splitTrailingUrlPunctuation(text)
        if (linkText.isEmpty()) {
            appendPlain(text)
        } else {
            appendLink(linkText, tag = "url_click", annotation = linkText)
            appendPlain(trailing)
        }
    }

    private fun appendLink(text: String, tag: String, annotation: String) {
        builder.pushStyle(linkStyle)
        val isolated = RtlBidiHelper.isolateLtr(text)
        val start = builder.length + 1
        builder.append(isolated)
        val end = builder.length - 1
        builder.addStringAnnotation(
            tag = tag,
            annotation = annotation,
            start = start,
            end = end
        )
        builder.pop()
    }
}
