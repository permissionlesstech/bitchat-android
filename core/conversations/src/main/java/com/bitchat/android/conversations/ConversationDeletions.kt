package com.bitchat.android.conversations

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

/**
 * Deletes messages for good: a deleted ID is remembered, so a copy that arrives later is not stored
 * again. Every function runs in the caller's transaction.
 */
internal class ConversationDeletions(
    private val aliasIndex: ConversationAliases,
    private val attachments: ConversationAttachments,
    private val maxRememberedIDs: Int
) {
    fun isDeleted(db: SQLiteDatabase, messageID: String): Boolean =
        db.longForQuery(
            "SELECT COUNT(*) FROM deleted_private_messages WHERE message_id = ?",
            arrayOf(messageID)
        ) > 0L

    fun remember(
        db: SQLiteDatabase,
        messageIDs: Collection<String>
    ) {
        val deletedAt = System.currentTimeMillis()
        messageIDs.forEach { messageID ->
            db.insertWithOnConflict(
                "deleted_private_messages",
                null,
                ContentValues().apply {
                    put("message_id", messageID)
                    put("deleted_at", deletedAt)
                },
                SQLiteDatabase.CONFLICT_REPLACE
            )
        }
    }

    /** Lets a message be stored again, for the undo of its deletion. */
    fun forget(db: SQLiteDatabase, messageID: String) {
        db.delete(
            "deleted_private_messages",
            "message_id = ?",
            arrayOf(messageID)
        )
    }

    fun pruneRememberedIDs(db: SQLiteDatabase) {
        val excess = (
            db.longForQuery(
                "SELECT COUNT(*) FROM deleted_private_messages",
                emptyArray()
            ) - maxRememberedIDs
            ).coerceAtLeast(0L)
        if (excess == 0L) return
        db.execSQL(
            """
            DELETE FROM deleted_private_messages
            WHERE message_id IN (
                SELECT message_id FROM deleted_private_messages
                ORDER BY deleted_at ASC
                LIMIT ?
            )
            """.trimIndent(),
            arrayOf(excess)
        )
    }

    /**
     * Returns the files nothing refers to any more. With [pendingDeletionID] they are kept for that
     * deletion's undo instead, and none are returned.
     */
    fun deleteConversation(
        db: SQLiteDatabase,
        conversationID: String,
        aliases: Set<String>,
        pendingDeletionID: String?
    ): Set<String> {
        val ids = linkedSetOf<String>()
        (aliases + conversationID).forEach { value ->
            ids.add(aliasIndex.resolve(db, value))
            ids.add(value)
        }
        ids.filter { it.isNotBlank() }.forEach { id ->
            db.execSQL(
                """
                INSERT OR REPLACE INTO deleted_private_messages(message_id, deleted_at)
                SELECT message_id, ? FROM private_messages
                WHERE conversation_id = ? COLLATE NOCASE
                """.trimIndent(),
                arrayOf<Any>(System.currentTimeMillis(), id)
            )
        }
        val messageIDs = ids
            .filter(String::isNotBlank)
            .flatMapTo(linkedSetOf()) { id ->
                messageIDsOf(db, id)
            }
        val attachmentCandidates = attachments.candidates(db, messageIDs)
        ids.filter { it.isNotBlank() }.forEach { id ->
            db.delete(
                "conversations",
                "conversation_id = ? COLLATE NOCASE",
                arrayOf(id)
            )
        }
        pruneRememberedIDs(db)
        val orphanedPaths = attachments.unreferencedPaths(db, attachmentCandidates)
        return if (pendingDeletionID != null) {
            orphanedPaths.forEach { path ->
                attachments.rememberPendingDeletion(db, pendingDeletionID, path)
            }
            emptySet()
        } else {
            orphanedPaths
        }
    }

    /** Returns the files nothing refers to any more. */
    fun deleteMessage(db: SQLiteDatabase, messageID: String): Set<String> {
        val attachmentCandidates = attachments.candidates(db, listOf(messageID))
        db.insertWithOnConflict(
            "deleted_private_messages",
            null,
            ContentValues().apply {
                put("message_id", messageID)
                put("deleted_at", System.currentTimeMillis())
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
        db.delete("private_messages", "message_id = ?", arrayOf(messageID))
        db.delete(
            "conversations",
            """
            NOT EXISTS (
                SELECT 1 FROM private_messages
                WHERE private_messages.conversation_id = conversations.conversation_id
            )
            """.trimIndent(),
            null
        )
        pruneRememberedIDs(db)
        return attachments.unreferencedPaths(db, attachmentCandidates)
    }

    private fun messageIDsOf(
        db: SQLiteDatabase,
        conversationID: String
    ): List<String> =
        db.query(
            "private_messages",
            arrayOf("message_id"),
            "conversation_id = ? COLLATE NOCASE",
            arrayOf(conversationID),
            null,
            null,
            null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }
}
