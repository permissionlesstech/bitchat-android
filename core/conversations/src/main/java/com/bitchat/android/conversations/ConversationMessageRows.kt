package com.bitchat.android.conversations

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.bitchat.android.conversations.ConversationRowCodec.Companion.MESSAGE_COLUMNS
import com.bitchat.android.conversations.ConversationRowCodec.Companion.PARTIALLY_DELIVERED_TYPE
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus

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

    /** Marks every message as read, or only the latest as unread. Returns the ID of the latter. */
    fun setConversationRead(
        db: SQLiteDatabase,
        conversationID: String,
        isRead: Boolean
    ): String? {
        if (isRead) {
            db.update(
                "private_messages",
                ContentValues().apply { put("is_read", 1) },
                "conversation_id = ? COLLATE NOCASE",
                arrayOf(conversationID)
            )
            return null
        }
        val latestMessageID = db.rawQuery(
            """
            SELECT message_id
            FROM private_messages
            WHERE conversation_id = ? COLLATE NOCASE
            ORDER BY arrival_sequence DESC
            LIMIT 1
            """.trimIndent(),
            arrayOf(conversationID)
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
        if (latestMessageID != null) {
            db.update(
                "private_messages",
                ContentValues().apply { put("is_read", 0) },
                "message_id = ?",
                arrayOf(latestMessageID)
            )
        }
        return latestMessageID
    }
}
