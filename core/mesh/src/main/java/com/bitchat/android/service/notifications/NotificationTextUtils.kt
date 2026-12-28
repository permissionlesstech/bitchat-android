package com.bitchat.android.service.notifications

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.model.mediaFileName
import com.bitchat.android.model.miniAppInvite

/**
 * Utilities for building human-friendly notification text/previews.
 */
object NotificationTextUtils {
    /** How the reader's language names what is not text. */
    class Labels(
        val photo: String,
        val voice: String,
        val video: String,
        val file: String,
        val miniApp: (name: String) -> String = { "Mini app: $it" },
        val reaction: (emoji: String) -> String
    ) {
        companion object {
            val ENGLISH = Labels("Sent an image", "Sent a voice message", "Sent a video", "Sent a file", reaction = { "reacted $it" })
        }
    }

    /**
     * Build a user-friendly notification preview for private messages, especially attachments.
     * Examples:
     * - Image: "Sent an image"
     * - Audio: "Sent a voice message"
     * - Video: "Sent a video"
     * - File: "file.pdf" or "Sent a file"
     * - Reaction: "reacted 👍"
     * - Reply: what its author wrote, without the quote
     * - Mini app: "Mini app: Chess"
     * - Text: original message content
     */
    fun buildPrivateMessagePreview(message: BitchatMessage, labels: Labels = Labels.ENGLISH): String {
        return try {
            when (message.type) {
                BitchatMessageType.Image -> labels.photo
                BitchatMessageType.Audio -> labels.voice
                BitchatMessageType.Video -> labels.video
                BitchatMessageType.File -> {
                    // Show just the filename (not the full path)
                    val name = message.mediaFileName
                    if (name.isNotBlank()) name else labels.file
                }
                else -> MessageReactionCodec.parse(message)?.let { labels.reaction(it.emoji) }
                    ?: message.miniAppInvite?.let { labels.miniApp(it.name) }
                    ?: MessageReplyCodec.bodyOf(message.content)
            }
        } catch (_: Exception) {
            // Fallback to original content on any error
            message.content
        }
    }
}
