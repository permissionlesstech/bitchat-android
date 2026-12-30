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

    /** Where a stored message is filed, and what is not part of the message itself. */
    data class Placement(val conversationID: String, val arrivalSequence: Long, val isRead: Boolean)

    fun placementOf(db: SQLiteDatabase, messageID: String): Placement? =
        db.rawQuery(
            "SELECT conversation_id, arrival_sequence, is_read FROM private_messages WHERE message_id = ?",
            arrayOf(messageID)
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            Placement(
                conversationID = cursor.string("conversation_id"),
                arrivalSequence = cursor.long("arrival_sequence"),
                isRead = cursor.boolean("is_read")
            )
        }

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

    /** Stores [message] in the place of [oldMessageID], at [arrivalSequence]. */
    fun replace(
        db: SQLiteDatabase,
        oldMessageID: String,
        arrivalSequence: Long,
        conversationID: String,
        message: BitchatMessage,
        isRead: Boolean
    ): ConversationUpsertResult {
        val attachmentCandidates = attachments.candidates(db, listOf(oldMessageID))
        db.delete("private_messages", "message_id = ?", arrayOf(oldMessageID))
        val values = codec.messageValues(message, conversationID, isRead)
            .apply { put("arrival_sequence", arrivalSequence) }
        db.insertOrThrow("private_messages", null, values)
        attachments.register(db, message)
        return ConversationUpsertResult(
            inserted = true,
            orphanedMediaPaths = attachments.unreferencedPaths(db, attachmentCandidates)
        )
    }

    /** Deletes a message whose shared ID is stored already. Returns the files nothing uses any more. */
    fun deleteDuplicate(db: SQLiteDatabase, messageID: String): Set<String> {
        val attachmentCandidates = attachments.candidates(db, listOf(messageID))
        db.delete("private_messages", "message_id = ?", arrayOf(messageID))
        return attachments.unreferencedPaths(db, attachmentCandidates)
    }

    fun replaceContent(db: SQLiteDatabase, message: BitchatMessage, content: String) {
        val replacement = message.copy(content = content)
        db.update(
            "private_messages",
            ContentValues().apply {
                put("payload_ciphertext", codec.encryptMessagePayload(replacement))
            },
            "message_id = ?",
            arrayOf(message.id)
        )
        attachments.register(db, replacement)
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
