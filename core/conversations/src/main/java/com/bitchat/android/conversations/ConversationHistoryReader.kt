package com.bitchat.android.conversations

import android.database.sqlite.SQLiteDatabase
import com.bitchat.android.model.BitchatMessage

/** Reads stored conversations as snapshots for [AppStateStore]. */
internal class ConversationHistoryReader(
    private val codec: ConversationRowCodec,
    private val aliasIndex: ConversationAliases
) {
    fun loadSnapshot(db: SQLiteDatabase): PersistedConversationSnapshot {
        return loadMessages(
            db = db,
            selection = null,
            selectionArgs = null,
            orderBy = "arrival_sequence ASC",
            displayNameConversationID = null
        )
    }

    /**
     * Loads one decrypted row per conversation for startup. Full histories are fetched only when
     * the user opens a chat, keeping cold-start work proportional to conversation count rather
     * than retained-message count.
     */
    fun loadInitialSnapshot(db: SQLiteDatabase): PersistedConversationSnapshot {
        return loadMessages(
            db = db,
            selection = """
                arrival_sequence IN (
                    SELECT MAX(arrival_sequence)
                    FROM private_messages
                    GROUP BY conversation_id
                )
            """.trimIndent(),
            selectionArgs = null,
            orderBy = "arrival_sequence ASC",
            displayNameConversationID = null
        )
    }

    fun loadConversation(db: SQLiteDatabase, conversationID: String): PersistedConversationSnapshot {
        val resolved = aliasIndex.resolve(db, conversationID)
        return loadMessages(
            db = db,
            selection = "conversation_id = ? COLLATE NOCASE",
            selectionArgs = arrayOf(resolved),
            orderBy = "arrival_sequence ASC",
            displayNameConversationID = resolved
        )
    }

    fun loadPhotosAndFiles(db: SQLiteDatabase, conversationID: String): List<BitchatMessage> =
        db.query(
            "private_messages",
            ConversationRowCodec.MESSAGE_COLUMNS,
            "conversation_id = ? COLLATE NOCASE AND message_type IN (${SHARED_MEDIA_TYPES.joinToString { "?" }})",
            arrayOf(
                aliasIndex.resolve(db, conversationID),
                *SHARED_MEDIA_TYPES.map { it.ordinal.toString() }.toTypedArray()
            ),
            null,
            null,
            "arrival_sequence ASC"
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(codec.readMessage(cursor)) }
        }

    private fun loadMessages(
        db: SQLiteDatabase,
        selection: String?,
        selectionArgs: Array<String>?,
        orderBy: String,
        displayNameConversationID: String?
    ): PersistedConversationSnapshot {
        val chats = linkedMapOf<String, MutableList<BitchatMessage>>()
        val readIDs = linkedSetOf<String>()
        val arrivalOrder = mutableListOf<String>()
        val receivedAtByMessageID = linkedMapOf<String, Long>()
        val arrivalSequenceByMessageID = linkedMapOf<String, Long>()
        db.query(
            "private_messages",
            ConversationRowCodec.MESSAGE_COLUMNS,
            selection,
            selectionArgs,
            null,
            null,
            orderBy
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val conversationID = cursor.string("conversation_id")
                val message = codec.readMessage(cursor)
                chats.getOrPut(conversationID) { mutableListOf() }.add(message)
                arrivalOrder.add(message.id)
                receivedAtByMessageID[message.id] = cursor.long("received_at")
                arrivalSequenceByMessageID[message.id] = cursor.long("arrival_sequence")
                if (cursor.boolean("is_read")) readIDs.add(message.id)
            }
        }
        return PersistedConversationSnapshot(
            chats = chats.mapValues { it.value.toList() },
            readMessageIDs = readIDs,
            arrivalOrder = arrivalOrder,
            deletedMessageIDs = loadDeletedMessageIDs(db),
            displayNames = loadConversationDisplayNames(db, displayNameConversationID),
            unreadCounts = loadUnreadCounts(db),
            receivedAtByMessageID = receivedAtByMessageID,
            arrivalSequenceByMessageID = arrivalSequenceByMessageID
        )
    }

    private fun loadConversationDisplayNames(
        db: SQLiteDatabase,
        conversationID: String?
    ): Map<String, String> {
        val selection = conversationID?.let { "conversation_id = ? COLLATE NOCASE" }
        val selectionArgs = conversationID?.let { arrayOf(it) }
        return db.query(
            "conversations",
            arrayOf("conversation_id", "display_name", "display_name_ciphertext"),
            selection,
            selectionArgs,
            null,
            null,
            null
        ).use { cursor ->
            buildMap {
                while (cursor.moveToNext()) {
                    val storedConversationID = cursor.string("conversation_id")
                    codec.readDisplayName(cursor)
                        ?.takeIf(String::isNotBlank)
                        ?.let { put(storedConversationID, it) }
                }
            }
        }
    }

    private fun loadDeletedMessageIDs(db: SQLiteDatabase): Set<String> {
        db.query(
            "deleted_private_messages",
            arrayOf("message_id"),
            null,
            null,
            null,
            null,
            "deleted_at ASC"
        ).use { cursor ->
            return buildSet {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }
    }

    private fun loadUnreadCounts(db: SQLiteDatabase): Map<String, Int> =
        db.rawQuery(
            """
            SELECT conversation_id, COUNT(*)
            FROM private_messages
            WHERE is_read = 0
            GROUP BY conversation_id
            """.trimIndent(),
            null
        ).use { cursor ->
            buildMap {
                while (cursor.moveToNext()) put(cursor.getString(0), cursor.getInt(1))
            }
        }
}
