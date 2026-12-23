package com.bitchat.android.service.notifications

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.model.mediaFileName

/**
 * Utilities for building human-friendly notification text/previews.
 */
object NotificationTextUtils {
    /**
     * Build a user-friendly notification preview for private messages, especially attachments.
     * Examples:
     * - Image: "Sent an image"
     * - Audio: "Sent a voice message"
     * - Video: "Sent a video"
     * - File: "file.pdf" or "Sent a file"
     * - Reaction: "reacted 👍"
     * - Reply: what its author wrote, without the quote
     * - Text: original message content
     */
    fun buildPrivateMessagePreview(message: BitchatMessage): String {
        return try {
            when (message.type) {
                BitchatMessageType.Image -> "Sent an image"
                BitchatMessageType.Audio -> "Sent a voice message"
                BitchatMessageType.Video -> "Sent a video"
                BitchatMessageType.File -> {
                    // Show just the filename (not the full path)
                    val name = message.mediaFileName
                    if (name.isNotBlank()) name else "Sent a file"
                }
                else -> MessageReactionCodec.parse(message)?.let { "reacted ${it.emoji}" }
                    ?: MessageReplyCodec.bodyOf(message.content)
            }
        } catch (_: Exception) {
            // Fallback to original content on any error
            message.content
        }
    }
}
