package com.bitchat.android.conversations

import android.database.sqlite.SQLiteDatabase

/**
 * Keeps private-message history within its limits by dropping the oldest messages, read ones first.
 *
 * Every function runs in the caller's transaction and returns the files nothing refers to any more.
 */
internal class ConversationRetention(
    private val attachments: ConversationAttachments,
    private val deletions: ConversationDeletions,
    private val maxMessagesPerConversation: Int,
    private val maxMessagesTotal: Int,
    private val maxPayloadBytes: Long,
    private val maxMediaBytes: Long
) {
    private companion object {
        const val PRUNE_BATCH_SIZE = 256
    }

    fun pruneToLimits(db: SQLiteDatabase): Set<String> {
        val orphanedMediaPaths = linkedSetOf<String>()
        db.rawQuery(
            "SELECT conversation_id FROM conversations",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                orphanedMediaPaths += pruneConversation(db, cursor.getString(0))
            }
        }

        var stats = storageStats(db)
        while (
            stats.messageCount > maxMessagesTotal ||
            stats.payloadBytes > maxPayloadBytes ||
            stats.mediaBytes > maxMediaBytes
        ) {
            val candidateLimit = if (stats.messageCount > maxMessagesTotal) {
                (stats.messageCount - maxMessagesTotal)
                    .coerceAtMost(PRUNE_BATCH_SIZE.toLong())
                    .toInt()
            } else {
                // Payload sizes vary, so recalculate after each removal instead of
                // discarding an entire batch unnecessarily.
                1
            }
            val candidates = pruneCandidates(
                db = db,
                readOnly = true,
                preserveLatest = true,
                limit = candidateLimit
            ).ifEmpty {
                pruneCandidates(
                    db = db,
                    readOnly = false,
                    preserveLatest = true,
                    limit = candidateLimit
                )
            }.ifEmpty {
                // A store with one message in every conversation still needs a hard bound.
                // Prefer retiring read conversations before unread ones.
                pruneCandidates(
                    db = db,
                    readOnly = true,
                    preserveLatest = false,
                    limit = candidateLimit
                )
            }.ifEmpty {
                pruneCandidates(
                    db = db,
                    readOnly = false,
                    preserveLatest = false,
                    limit = candidateLimit
                )
            }
            if (candidates.isEmpty()) break
            deletions.remember(db, candidates)
            val attachmentCandidates = attachments.candidates(db, candidates)
            candidates.forEach { messageID ->
                db.delete("private_messages", "message_id = ?", arrayOf(messageID))
            }
            orphanedMediaPaths +=
                attachments.unreferencedPaths(db, attachmentCandidates)
            deleteEmptyConversations(db)
            deletions.pruneRememberedIDs(db)
            stats = storageStats(db)
        }
        return orphanedMediaPaths
    }

    fun pruneConversation(
        db: SQLiteDatabase,
        conversationID: String
    ): Set<String> {
        val count = db.longForQuery(
            "SELECT COUNT(*) FROM private_messages WHERE conversation_id = ? COLLATE NOCASE",
            arrayOf(conversationID)
        )
        val excess = (count - maxMessagesPerConversation).coerceAtLeast(0L)
        if (excess == 0L) return emptySet()
        return db.rawQuery(
            """
            SELECT message_id
            FROM private_messages
            WHERE conversation_id = ? COLLATE NOCASE
                AND arrival_sequence < (
                    SELECT MAX(arrival_sequence)
                    FROM private_messages
                    WHERE conversation_id = ? COLLATE NOCASE
                )
            ORDER BY is_read DESC, arrival_sequence ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(conversationID, conversationID, excess.toString())
        ).use { cursor ->
            val ids = mutableListOf<String>()
            while (cursor.moveToNext()) ids.add(cursor.getString(0))
            val attachmentCandidates = attachments.candidates(db, ids)
            deletions.remember(db, ids)
            ids.forEach { db.delete("private_messages", "message_id = ?", arrayOf(it)) }
            deletions.pruneRememberedIDs(db)
            attachments.unreferencedPaths(db, attachmentCandidates)
        }
    }

    private fun storageStats(db: SQLiteDatabase): ConversationStorageStats =
        db.rawQuery(
            """
            SELECT COUNT(*),
                COALESCE(SUM(
                    COALESCE(length(payload_ciphertext), 0)
                ), 0),
                COALESCE((
                    SELECT SUM(unique_attachment.byte_size)
                    FROM (
                        SELECT MAX(byte_size) AS byte_size
                        FROM message_attachments
                        GROUP BY path_hash
                    ) AS unique_attachment
                ), 0)
            FROM private_messages
            """.trimIndent(),
            null
        ).use { cursor ->
            cursor.moveToFirst()
            ConversationStorageStats(
                messageCount = cursor.getLong(0),
                payloadBytes = cursor.getLong(1),
                mediaBytes = cursor.getLong(2)
            )
        }

    private fun pruneCandidates(
        db: SQLiteDatabase,
        readOnly: Boolean,
        preserveLatest: Boolean,
        limit: Int
    ): List<String> {
        val readClause = if (readOnly) "AND candidate.is_read = 1" else ""
        val newerMessageClause = if (preserveLatest) {
            """
            AND EXISTS (
                SELECT 1
                FROM private_messages AS newer
                WHERE newer.conversation_id = candidate.conversation_id
                    AND newer.arrival_sequence > candidate.arrival_sequence
            )
            """.trimIndent()
        } else {
            ""
        }
        return db.rawQuery(
            """
            SELECT candidate.message_id
            FROM private_messages AS candidate
            WHERE 1 = 1
            $newerMessageClause
            $readClause
            ORDER BY candidate.arrival_sequence ASC
            LIMIT $limit
            """.trimIndent(),
            null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }
    }

    private fun deleteEmptyConversations(db: SQLiteDatabase) {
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
    }

    private data class ConversationStorageStats(
        val messageCount: Long,
        val payloadBytes: Long,
        val mediaBytes: Long
    )
}
