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
     * - Image: "📷 sent an image"
     * - Audio: "🎤 sent a voice message"
     * - Video: "🎥 sent a video"
     * - File (pdf): "📄 file.pdf"
     * - Reaction: "reacted 👍"
 * - Reply: what its author wrote, without the quote
     * - Text: original message content
     */
    fun buildPrivateMessagePreview(message: BitchatMessage): String {
        return try {
            when (message.type) {
                BitchatMessageType.Image -> "📷 sent an image"
                BitchatMessageType.Audio -> "🎤 sent a voice message"
                BitchatMessageType.Video -> "🎥 sent a video"
                BitchatMessageType.File -> {
                    // Show just the filename (not the full path)
                    val name = message.mediaFileName
                    if (name.isNotBlank()) {
                        val lower = name.lowercase()
                        val icon = when {
                            lower.endsWith(".pdf") -> "📄"
                            lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z") -> "🗜️"
                            lower.endsWith(".doc") || lower.endsWith(".docx") -> "📄"
                            lower.endsWith(".xls") || lower.endsWith(".xlsx") -> "📊"
                            lower.endsWith(".ppt") || lower.endsWith(".pptx") -> "📈"
                            else -> "📎"
                        }
                        "$icon $name"
                    } else {
                        "📎 sent a file"
                    }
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
