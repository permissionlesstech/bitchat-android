package com.bitchat.android.conversations

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.bitchat.android.conversations.ConversationRowCodec.Companion.MESSAGE_COLUMNS
import com.bitchat.android.conversations.ConversationRowCodec.Companion.PARTIALLY_DELIVERED_TYPE
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.MessageReactionCodec

/** Stores and changes single messages. Everything that writes runs in the caller's transaction. */
internal class ConversationMessageRows(
    private val codec: ConversationRowCodec,
    private val attachments: ConversationAttachments
) {
    fun find(db: SQLiteDatabase, messageID: String): BitchatMessage? =
        db.rawQuery(
            "SELECT ${MESSAGE_COLUMNS.joinToString(",")} " +
                "FROM private_messages WHERE message_id = ?",
            arrayOf(messageID)
        ).use { cursor -> if (cursor.moveToFirst()) codec.readMessage(cursor) else null }

    /** Returns false, and changes nothing, if a message with this ID is stored already. */
    fun insertIfAbsent(
        db: SQLiteDatabase,
        message: BitchatMessage,
        conversationID: String,
        isRead: Boolean
    ): Boolean {
        val inserted = db.insertWithOnConflict(
            "private_messages",
            null,
            codec.messageValues(message, conversationID, isRead),
            SQLiteDatabase.CONFLICT_IGNORE
        )
        if (inserted == -1L) return false
        attachments.register(db, message)
        return true
    }

    /**
     * Stores [message] in the place of [oldMessageID], keeping its arrival position. Returns null if
     * the old row is gone or the new ID is already stored.
     */
    fun replace(
        db: SQLiteDatabase,
        oldMessageID: String,
        conversationID: String,
        message: BitchatMessage,
        isRead: Boolean
    ): ConversationUpsertResult? {
        val sequence = db.rawQuery(
            "SELECT arrival_sequence FROM private_messages WHERE message_id = ?",
            arrayOf(oldMessageID)
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
            ?: return null
        val newIDStored = db.rawQuery(
            "SELECT 1 FROM private_messages WHERE message_id = ?",
            arrayOf(message.id)
        ).use { it.moveToFirst() }
        if (newIDStored) return null

        val attachmentCandidates = attachments.candidates(db, listOf(oldMessageID))
        db.delete("private_messages", "message_id = ?", arrayOf(oldMessageID))
        val values = codec.messageValues(message, conversationID, isRead)
            .apply { put("arrival_sequence", sequence) }
        db.insertOrThrow("private_messages", null, values)
        attachments.register(db, message)
        return ConversationUpsertResult(
            inserted = true,
            orphanedMediaPaths = attachments.unreferencedPaths(db, attachmentCandidates)
        )
    }

    /** Returns false if the message does not exist (any more). */
    fun replaceContent(db: SQLiteDatabase, messageID: String, content: String): Boolean {
        val current = find(db, messageID) ?: return false
        val replacement = current.copy(content = content)
        db.update(
            "private_messages",
            ContentValues().apply {
                put("payload_ciphertext", codec.encryptMessagePayload(replacement))
            },
            "message_id = ?",
            arrayOf(messageID)
        )
        attachments.register(db, replacement)
        return true
    }

    /** Marks messages that were still being sent as failed. */
    fun failInterruptedTransfers(db: SQLiteDatabase) {
        val interrupted = DeliveryStatus.Failed("interrupted")
        val messages = db.rawQuery(
            "SELECT ${MESSAGE_COLUMNS.joinToString(",")} " +
                "FROM private_messages WHERE delivery_type = ?",
            arrayOf(PARTIALLY_DELIVERED_TYPE.toString())
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(codec.readMessage(cursor)) }
        }
        messages.forEach { message ->
            setDeliveryStatus(db, message, interrupted)
        }
    }

    fun setDeliveryStatus(db: SQLiteDatabase, message: BitchatMessage, status: DeliveryStatus) {
        db.update(
            "private_messages",
            ContentValues().apply {
                putAll(codec.deliveryValues(status, includeSensitiveText = false))
                put(
                    "payload_ciphertext",
                    codec.encryptMessagePayload(message.copy(deliveryStatus = status))
                )
            },
            "message_id = ?",
            arrayOf(message.id)
        )
    }

    fun markRead(db: SQLiteDatabase, messageID: String) {
        db.update(
            "private_messages",
            ContentValues().apply { put("is_read", 1) },
            "message_id = ?",
            arrayOf(messageID)
        )
    }

    fun isRead(db: SQLiteDatabase, messageID: String): Boolean =
        db.rawQuery(
            "SELECT is_read FROM private_messages WHERE message_id = ?",
            arrayOf(messageID)
        ).use { cursor -> cursor.moveToFirst() && cursor.boolean("is_read") }

    /** Marks everything stored for [conversationID] read except [notShownMessageIDs]. */
    fun markConversationRead(
        db: SQLiteDatabase,
        conversationID: String,
        notShownMessageIDs: Set<String>
    ) {
        val notShown = notShownMessageIDs.joinToString(",") { "?" }
        db.update(
            "private_messages",
            ContentValues().apply { put("is_read", 1) },
            "conversation_id = ? COLLATE NOCASE AND is_read = 0 " +
                "AND message_id NOT IN ($notShown)",
            arrayOf(conversationID, *notShownMessageIDs.toTypedArray())
        )
    }

    /** Marks the latest incoming message unread, or without one the latest of any kind. */
    fun markConversationUnread(db: SQLiteDatabase, conversationID: String) {
        val messageID = messageToMarkUnread(db, conversationID) ?: return
        db.update(
            "private_messages",
            ContentValues().apply { put("is_read", 0) },
            "message_id = ?",
            arrayOf(messageID)
        )
    }

    private fun messageToMarkUnread(db: SQLiteDatabase, conversationID: String): String? =
        db.rawQuery(
            """
            SELECT ${MESSAGE_COLUMNS.joinToString(",")}
            FROM private_messages
            WHERE conversation_id = ? COLLATE NOCASE
            ORDER BY arrival_sequence DESC
            """.trimIndent(),
            arrayOf(conversationID)
        ).use { cursor ->
            // Encrypted, so only reading a message tells who wrote it and whether it is a reaction.
            var latestID: String? = null
            while (cursor.moveToNext()) {
                val message = codec.readMessage(cursor)
                if (message.author == MessageAuthor.Other && !MessageReactionCodec.isReaction(message)) {
                    return message.id
                }
                latestID = latestID ?: message.id
            }
            latestID
        }
}
