package com.bitchat.android.ui.replies

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.model.ParsedReply
import com.bitchat.android.model.ReplyTarget
import com.bitchat.android.model.miniAppInvite
import com.bitchat.android.ui.CashuTokenDecoder

/**
 * What a quote says in place of a message that is not text. iOS writes these in the sender's
 * language, so a quote of a photo from another language may not match ours.
 */
data class ReplyPreviewLabels(
    val photo: String,
    val voice: String,
    val video: String,
    val file: String,
    /** A format for the name of the app. */
    val miniApp: String = "Mini app: %1\$s"
) {
    companion object {
        /** The labels an English-language iPhone sends, and ours for a video, which iOS has no word for. */
        val ENGLISH = ReplyPreviewLabels(
            photo = "Photo", voice = "Voice message", video = "Video", file = "File"
        )
    }
}

@Composable
fun rememberReplyPreviewLabels(): ReplyPreviewLabels {
    val photo = stringResource(R.string.reply_preview_photo)
    val voice = stringResource(R.string.reply_preview_voice)
    val video = stringResource(R.string.reply_preview_video)
    val file = stringResource(R.string.reply_preview_file)
    // The format itself: the name comes later.
    val miniApp = stringResource(R.string.mini_app_preview)
    return remember(photo, voice, video, file, miniApp) { ReplyPreviewLabels(photo, voice, video, file, miniApp) }
}

/** Replying to messages and finding the message a reply quotes. */
object QuotedReplies {
    /** iOS says this instead of quoting an ecash token, which would hand it to everyone again. */
    internal const val CASHU_PREVIEW = "Cashu ecash"

    /** The quote for a reply to [message], or null when it cannot be replied to. */
    fun target(message: BitchatMessage, labels: ReplyPreviewLabels): ReplyTarget? {
        if (!canReply(message)) return null
        val snippet = MessageReplyCodec.snippet(preview(message, labels))
        if (snippet.isEmpty()) return null
        return ReplyTarget(messageID = message.id, sender = message.sender, snippet = snippet)
    }

    /** People's messages can be replied to; app notices and reactions cannot. */
    fun canReply(message: BitchatMessage): Boolean =
        !message.isAppNotice &&
            message.sender.isNotBlank() &&
            !MessageReactionCodec.isReaction(message)

    /** One line describing [message], as iOS `formattedPreview` describes it to a quote. */
    fun preview(message: BitchatMessage, labels: ReplyPreviewLabels): String = when (message.type) {
        BitchatMessageType.Image -> labels.photo
        BitchatMessageType.Audio -> labels.voice
        BitchatMessageType.Video -> labels.video
        BitchatMessageType.File -> labels.file
        else -> {
            message.miniAppInvite?.let { return labels.miniApp.format(it.name) }
            val body = MessageReplyCodec.bodyOf(message.content)
            if (CashuTokenDecoder.extractTokens(body, max = 1).isNotEmpty()) CASHU_PREVIEW
            else MessageReplyCodec.singleLine(body)
        }
    }

    /**
     * The message [reply] quotes, searching [messages] (oldest first) backwards from the reply, as
     * iOS does: the newest earlier message from the quoted sender whose text holds the snippet.
     */
    fun findQuoted(
        messages: List<BitchatMessage>,
        reply: BitchatMessage,
        quote: ParsedReply,
        labels: ReplyPreviewLabels
    ): BitchatMessage? {
        val replyIndex = messages.indexOfLast { it.id == reply.id }
        val searchEnd = if (replyIndex >= 0) replyIndex else messages.size
        for (index in searchEnd - 1 downTo 0) {
            val candidate = messages[index]
            if (!canReply(candidate)) continue
            if (!candidate.sender.equals(quote.quotedSender, ignoreCase = true)) continue
            if (matches(quote.quotedSnippet, candidate, labels)) return candidate
        }
        return null
    }

    private fun matches(
        snippet: String,
        candidate: BitchatMessage,
        labels: ReplyPreviewLabels
    ): Boolean {
        val isText = candidate.type == BitchatMessageType.Message && candidate.miniAppInvite == null
        // A media message holds a file path or a server reference, never words to match.
        val rawBody = if (isText) candidate.content else null
        if (MessageReplyCodec.matchesSnippet(snippet, preview(candidate, labels), rawBody)) {
            return true
        }
        return !isText && labels != ReplyPreviewLabels.ENGLISH &&
            MessageReplyCodec.matchesSnippet(
                snippet,
                preview(candidate, ReplyPreviewLabels.ENGLISH),
                null
            )
    }
}
