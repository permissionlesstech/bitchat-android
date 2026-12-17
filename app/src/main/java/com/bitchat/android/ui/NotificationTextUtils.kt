package com.bitchat.android.ui

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory

/**
 * Utilities for building human-friendly notification text/previews.
 */
object NotificationTextUtils {
    /** Taking a reaction back is not news; everything else is. */
    fun isWorthNotifying(message: BitchatMessage): Boolean {
        if (!MessageReactionCodec.isReaction(message)) return true
        val conversationID = message.senderPeerID
            ?.let(ContactDirectory::canonicalConversationId)
            ?: return true
        val conversation = AppStateStore.privateMessages.value[conversationID].orEmpty()
        return !MessageReactionCodec.isRemoval(message, conversation)
    }

    /**
     * Build a user-friendly notification preview for private messages, especially attachments.
     * Examples:
     * - Image: "📷 sent an image"
     * - Audio: "🎤 sent a voice message"
     * - File (pdf): "📄 file.pdf"
     * - Reaction: "reacted 👍"
     * - Text: original message content
     */
    fun buildPrivateMessagePreview(message: BitchatMessage): String {
        return try {
            when (message.type) {
                BitchatMessageType.Image -> "📷 sent an image"
                BitchatMessageType.Audio -> "🎤 sent a voice message"
                BitchatMessageType.File -> {
                    // Show just the filename (not the full path)
                    val name = try { java.io.File(message.content).name } catch (_: Exception) { null }
                    if (!name.isNullOrBlank()) {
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
                    ?: message.content
            }
        } catch (_: Exception) {
            // Fallback to original content on any error
            message.content
        }
    }
}
