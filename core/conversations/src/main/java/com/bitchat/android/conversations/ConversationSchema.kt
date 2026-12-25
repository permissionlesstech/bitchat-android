package com.bitchat.android.conversations

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

/**
 * Creates the tables of [ConversationDatabase] and migrates those of older versions.
 *
 * SQLite calls this while it opens the database, so nothing here may ask the open helper for one.
 */
internal class ConversationSchema(
    private val codec: ConversationRowCodec,
    private val attachments: ConversationAttachments,
    private val nearby: NearbyHistory
) {
    fun create(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE conversations (
                conversation_id TEXT COLLATE NOCASE PRIMARY KEY NOT NULL,
                display_name TEXT,
                display_name_ciphertext BLOB,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE conversation_aliases (
                alias TEXT COLLATE NOCASE PRIMARY KEY NOT NULL,
                conversation_id TEXT COLLATE NOCASE NOT NULL,
                FOREIGN KEY(conversation_id) REFERENCES conversations(conversation_id)
                    ON DELETE CASCADE ON UPDATE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE private_messages (
                arrival_sequence INTEGER PRIMARY KEY AUTOINCREMENT,
                message_id TEXT UNIQUE NOT NULL,
                conversation_id TEXT COLLATE NOCASE NOT NULL,
                sender TEXT NOT NULL,
                content TEXT NOT NULL,
                message_type INTEGER NOT NULL,
                sent_at INTEGER NOT NULL,
                received_at INTEGER NOT NULL,
                is_relay INTEGER NOT NULL,
                original_sender TEXT,
                is_private INTEGER NOT NULL,
                recipient_nickname TEXT,
                sender_peer_id TEXT,
                mentions_json TEXT,
                channel_name TEXT,
                encrypted_content BLOB,
                is_encrypted INTEGER NOT NULL,
                delivery_type INTEGER NOT NULL,
                delivery_text TEXT,
                delivery_at INTEGER,
                delivery_reached INTEGER,
                delivery_total INTEGER,
                sender_nostr_pubkey TEXT,
                payload_ciphertext BLOB NOT NULL,
                is_read INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY(conversation_id) REFERENCES conversations(conversation_id)
                    ON DELETE CASCADE ON UPDATE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX idx_private_messages_conversation_arrival " +
                "ON private_messages(conversation_id, arrival_sequence)"
        )
        db.execSQL(
            "CREATE INDEX idx_private_messages_read_arrival " +
                "ON private_messages(is_read, arrival_sequence)"
        )
        createAttachmentsTable(db)
        db.execSQL(
            "CREATE INDEX idx_conversation_aliases_conversation " +
                "ON conversation_aliases(conversation_id)"
        )
        db.execSQL(
            """
            CREATE TABLE deleted_private_messages (
                message_id TEXT PRIMARY KEY NOT NULL,
                deleted_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX idx_deleted_private_messages_time " +
                "ON deleted_private_messages(deleted_at)"
        )
        createPendingMediaDeletionsTable(db)
        nearby.createTables(db)
    }

    fun upgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        var version = oldVersion
        if (version == 1) {
            migrateVersion1To2(db)
            version = 2
        }
        if (version == 2) {
            db.execSQL(
                "ALTER TABLE private_messages " +
                    "ADD COLUMN received_at INTEGER NOT NULL DEFAULT 0"
            )
            db.execSQL(
                "UPDATE private_messages SET received_at = sent_at WHERE received_at = 0"
            )
            version = 3
        }
        if (version == 3) {
            createAttachmentsTable(db)
            db.query(
                "private_messages",
                ConversationRowCodec.MESSAGE_COLUMNS,
                null,
                null,
                null,
                null,
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    attachments.register(db, codec.readMessage(cursor))
                }
            }
            version = 4
        }
        if (version == 4) {
            createPendingMediaDeletionsTable(db)
            version = 5
        }
        if (version == 5) {
            nearby.createTables(db)
            nearby.rememberUpgrade(db, System.currentTimeMillis())
            version = 6
        }
        check(version == newVersion) {
            "Missing conversation database migration from $version to $newVersion"
        }
    }

    private fun migrateVersion1To2(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE conversations ADD COLUMN display_name_ciphertext BLOB")
        db.execSQL("ALTER TABLE private_messages ADD COLUMN payload_ciphertext BLOB")

        db.query(
            "conversations",
            arrayOf("conversation_id", "display_name"),
            "display_name IS NOT NULL AND display_name != ''",
            null,
            null,
            null,
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val conversationID = cursor.getString(0)
                val displayName = cursor.getString(1)
                db.update(
                    "conversations",
                    ContentValues().apply {
                        put(
                            "display_name_ciphertext",
                            codec.encryptDisplayName(conversationID, displayName)
                        )
                        putNull("display_name")
                    },
                    "conversation_id = ? COLLATE NOCASE",
                    arrayOf(conversationID)
                )
            }
        }

        db.query(
            "private_messages",
            ConversationRowCodec.LEGACY_MESSAGE_COLUMNS,
            null,
            null,
            null,
            null,
            "arrival_sequence ASC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val message = codec.readLegacyMessage(cursor)
                db.update(
                    "private_messages",
                    ContentValues().apply {
                        put(
                            "payload_ciphertext",
                            codec.encryptMessagePayload(message)
                        )
                        codec.scrubLegacyPayloadColumns(this)
                    },
                    "message_id = ?",
                    arrayOf(message.id)
                )
            }
        }
    }

    /** Files of conversations whose deletion can still be undone. */
    private fun createPendingMediaDeletionsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS pending_media_deletions (
                deletion_id TEXT NOT NULL,
                path_hash BLOB NOT NULL,
                path_ciphertext BLOB NOT NULL,
                PRIMARY KEY (deletion_id, path_hash)
            )
            """.trimIndent()
        )
    }

    private fun createAttachmentsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS message_attachments (
                message_id TEXT PRIMARY KEY NOT NULL,
                path_hash BLOB NOT NULL,
                path_ciphertext BLOB NOT NULL,
                byte_size INTEGER NOT NULL,
                FOREIGN KEY(message_id) REFERENCES private_messages(message_id)
                    ON DELETE CASCADE ON UPDATE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_message_attachments_path_hash " +
                "ON message_attachments(path_hash)"
        )
    }
}
