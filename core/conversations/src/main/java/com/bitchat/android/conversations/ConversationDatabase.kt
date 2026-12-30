package com.bitchat.android.conversations

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.canBecome

/**
 * The SQLite database of bounded private-message history and of the public mesh chat ([nearby]):
 * opens it and decides what is one transaction. The classes it hands the open database to own the
 * tables.
 *
 * Conversation rows are intentionally tiny and remain until explicit deletion. Message rows are
 * bounded by per-conversation, global-row, and payload-byte limits. Media bytes stay in the app's
 * existing media storage; SQLite only stores the message metadata/path already present in content.
 */
internal class ConversationDatabase(
    context: Context,
    databaseName: String = DEFAULT_DATABASE_NAME,
    maxMessagesPerConversation: Int = MAX_MESSAGES_PER_CONVERSATION,
    maxMessagesTotal: Int = MAX_MESSAGES_TOTAL,
    maxPayloadBytes: Long = MAX_PAYLOAD_BYTES,
    maxMediaBytes: Long = MAX_MEDIA_BYTES,
    private val storageCipher: ConversationStorageCipher =
        AndroidConversationStorageCipher()
) : SQLiteOpenHelper(context, databaseName, null, DATABASE_VERSION) {

    companion object {
        private const val TAG = "ConversationDatabase"
        const val MAX_MESSAGES_PER_CONVERSATION = 1_000
        const val MAX_MESSAGES_TOTAL = 20_000
        const val MAX_PAYLOAD_BYTES = 32L * 1024L * 1024L
        const val MAX_MEDIA_BYTES = 256L * 1024L * 1024L

        internal const val DEFAULT_DATABASE_NAME = "private_conversations.db"
        internal const val DATABASE_VERSION = 6
        private const val PRUNE_INTERVAL = 64
    }

    private val applicationContext = context.applicationContext
    private val codec = ConversationRowCodec(storageCipher)
    private val attachments = ConversationAttachments(applicationContext, storageCipher)

    /** The public chat keeps its own tables, so what strangers send cannot push out a private message. */
    val nearby = NearbyHistory(this, attachments, storageCipher, maxMediaBytes)

    private val aliasIndex = ConversationAliases(codec)
    private val schema = ConversationSchema(codec, attachments, nearby)
    private val reader = ConversationHistoryReader(codec, aliasIndex)
    private val messageRows = ConversationMessageRows(codec, attachments)
    private val deletions = ConversationDeletions(aliasIndex, attachments, maxMessagesTotal)
    private val retention = ConversationRetention(
        attachments = attachments,
        deletions = deletions,
        maxMessagesPerConversation = maxMessagesPerConversation,
        maxMessagesTotal = maxMessagesTotal,
        maxPayloadBytes = maxPayloadBytes,
        maxMediaBytes = maxMediaBytes
    )
    private var writesSinceGlobalPrune = 0

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        db.execSQL("PRAGMA auto_vacuum = INCREMENTAL")
        // Overwrite cells removed while migrating legacy plaintext payload columns.
        db.rawQuery("PRAGMA secure_delete = ON", null).use { cursor ->
            if (cursor.moveToFirst()) Unit
        }
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        // A v1 database may have written plaintext pages to its WAL before the encrypted migration.
        // Truncating it after SQLite's upgrade transaction prevents those historical frames from
        // lingering after the scrubbed rows are committed.
        runCatching {
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
                if (cursor.moveToFirst()) Unit
            }
        }.onFailure { error ->
            Log.w(TAG, "Unable to truncate conversation WAL: ${error.message}")
        }
    }

    override fun onCreate(db: SQLiteDatabase) = schema.create(db)

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        schema.upgrade(db, oldVersion, newVersion)

    fun loadSnapshot(): PersistedConversationSnapshot = reader.loadSnapshot(readableDatabase)

    fun loadInitialSnapshot(): PersistedConversationSnapshot =
        reader.loadInitialSnapshot(readableDatabase)

    fun loadConversation(conversationID: String): PersistedConversationSnapshot =
        reader.loadConversation(readableDatabase, conversationID)

    fun loadPhotosAndFiles(conversationID: String): List<BitchatMessage> =
        reader.loadPhotosAndFiles(readableDatabase, conversationID)

    /**
     * Stores [message], or updates its read state if it is stored already. An ID that another
     * conversation uses is refused, so a sender cannot pull that conversation into their own.
     */
    fun upsertMessage(
        conversationID: String,
        aliases: Set<String>,
        displayName: String?,
        message: BitchatMessage,
        isRead: Boolean
    ): ConversationUpsertResult {
        val normalizedID = conversationID.trim()
        if (normalizedID.isBlank()) {
            return ConversationUpsertResult(inserted = false, orphanedMediaPaths = emptySet())
        }
        val normalizedAliases = aliasIndex.normalize(normalizedID, aliases)
        val now = System.currentTimeMillis()
        val orphanedMediaPaths = linkedSetOf<String>()
        var messageInserted = false
        writableDatabase.inTransaction {
            if (deletions.isDeleted(this, message.id)) return@inTransaction
            val existing = messageRows.placementOf(this, message.id)
            if (existing != null &&
                !aliasIndex.isSameConversation(this, existing.conversationID, normalizedAliases)
            ) {
                return@inTransaction
            }
            aliasIndex.merge(
                db = this,
                targetConversationID = normalizedID,
                aliases = normalizedAliases,
                displayName = displayName,
                now = now
            )
            if (existing == null) {
                messageInserted = messageRows.insertIfAbsent(this, message, normalizedID, isRead)
            } else if (isRead && !existing.isRead) {
                messageRows.markRead(this, message.id)
            }
            aliasIndex.updateMetadata(this, normalizedID, displayName, now)
            orphanedMediaPaths += retention.pruneConversation(this, normalizedID)
        }

        writesSinceGlobalPrune += 1
        if (writesSinceGlobalPrune >= PRUNE_INTERVAL) {
            writesSinceGlobalPrune = 0
            orphanedMediaPaths += pruneToRetentionLimits()
        }
        return ConversationUpsertResult(
            inserted = messageInserted,
            orphanedMediaPaths = orphanedMediaPaths
        )
    }

    /** Marks messages that were still being sent as failed. */
    fun failInterruptedTransfers() {
        writableDatabase.inTransaction { messageRows.failInterruptedTransfers(this) }
    }

    /**
     * Points a message at new content, such as a just-downloaded media file. That file adds media
     * bytes no insert accounted for, so the retention limits are enforced right away.
     * `replaced` is false if the message does not exist (any more), is not the [expected] one, or
     * belongs to another conversation than [conversationID].
     */
    fun replaceMessageContent(
        expected: BitchatMessage,
        content: String,
        conversationID: String? = null,
        aliases: Set<String> = emptySet()
    ): ConversationContentReplacement {
        val normalizedAliases = conversationID?.trim()?.takeIf(String::isNotBlank)
            ?.let { aliasIndex.normalize(it, aliases) }
        val replaced = writableDatabase.inTransaction {
            val placement = messageRows.placementOf(this, expected.id) ?: return@inTransaction false
            val stored = messageRows.find(this, expected.id) ?: return@inTransaction false
            val sameConversation = normalizedAliases != null &&
                aliasIndex.isSameConversation(this, placement.conversationID, normalizedAliases)
            if (normalizedAliases != null && !sameConversation) return@inTransaction false
            if (!stored.matchesContentReplacementTarget(expected, allowLiveVoiceFallback = sameConversation)) {
                return@inTransaction false
            }
            messageRows.replaceContent(this, stored, content)
            true
        }
        return ConversationContentReplacement(
            replaced = replaced,
            orphanedMediaPaths = if (replaced) pruneToRetentionLimits() else emptySet()
        )
    }

    fun updateDeliveryStatus(messageID: String, status: DeliveryStatus) {
        val db = writableDatabase
        val existing = messageRows.find(db, messageID) ?: return
        if (!existing.deliveryStatus.canBecome(status)) return
        db.inTransaction {
            val current = messageRows.find(this, messageID) ?: return@inTransaction
            messageRows.setDeliveryStatus(this, current, status)
        }
    }

    fun loadUnreadMessageIDs(): Map<String, Set<String>> =
        reader.loadUnreadMessageIDs(readableDatabase)

    /**
     * Marks everything stored for [conversationID] and its [aliases] read except
     * [notShownMessageIDs], or its latest incoming message unread. Without an incoming one it is the
     * latest of any kind.
     */
    fun setConversationRead(
        conversationID: String,
        aliases: Set<String>,
        isRead: Boolean,
        notShownMessageIDs: Set<String> = emptySet()
    ) {
        writableDatabase.inTransaction {
            val resolved = aliasIndex.resolve(this, conversationID)
            if (isRead) {
                aliases.mapTo(mutableSetOf(resolved)) { aliasIndex.resolve(this, it) }
                    .forEach { messageRows.markConversationRead(this, it, notShownMessageIDs) }
            } else {
                messageRows.markConversationUnread(this, resolved)
            }
        }
    }

    fun mergeAliases(targetConversationID: String, aliases: Set<String>) {
        if (targetConversationID.isBlank()) return
        writableDatabase.inTransaction {
            aliasIndex.merge(
                db = this,
                targetConversationID = targetConversationID,
                aliases = aliases + targetConversationID,
                displayName = null,
                now = System.currentTimeMillis()
            )
        }
    }

    fun updateConversationIdentity(
        conversationID: String,
        aliases: Set<String>,
        displayName: String
    ) {
        if (conversationID.isBlank() || displayName.isBlank()) return
        writableDatabase.inTransaction {
            aliasIndex.merge(
                db = this,
                targetConversationID = conversationID,
                aliases = aliases + conversationID,
                displayName = displayName,
                now = System.currentTimeMillis()
            )
        }
    }

    /**
     * Returns the files nothing refers to any more. With [pendingDeletionID] they are remembered
     * under it for [pendingMediaDeletions] instead, and none are returned.
     */
    fun deleteConversation(
        conversationID: String,
        aliases: Set<String>,
        pendingDeletionID: String? = null
    ): Set<String> =
        writableDatabase.inTransaction {
            deletions.deleteConversation(this, conversationID, aliases, pendingDeletionID)
        }

    /**
     * The files [deleteConversation] kept for [deletionID] that nothing else uses: no message and
     * no other deletion that can still be undone. With a null [deletionID], as on start, when no
     * deletion can be undone any more, the files of every deletion that no message uses.
     */
    fun pendingMediaDeletions(deletionID: String?): Set<String> =
        writableDatabase.inTransaction { attachments.pendingDeletions(this, deletionID) }

    /** Forgets what [deleteConversation] kept for [deletionID], or for every deletion. */
    fun forgetPendingMediaDeletions(deletionID: String?) {
        attachments.forgetPendingDeletions(writableDatabase, deletionID)
    }

    /**
     * Stores [message] in the place of [oldMessageID], keeping its arrival position, so a message
     * that learns its shared ID does not move to the end of the conversation. It stays read if the
     * old row was, or if [isRead] says so. Falls back to a plain upsert when the old row is gone;
     * refuses cross-conversation ID collisions.
     */
    fun replaceMessage(
        oldMessageID: String,
        conversationID: String,
        aliases: Set<String>,
        displayName: String?,
        message: BitchatMessage,
        isRead: Boolean
    ): ConversationUpsertResult {
        val refused = ConversationUpsertResult(inserted = false, orphanedMediaPaths = emptySet())
        val normalizedID = conversationID.trim()
        if (normalizedID.isBlank()) return refused
        val normalizedAliases = aliasIndex.normalize(normalizedID, aliases)
        val replaced = writableDatabase.inTransaction {
            if (deletions.isDeleted(this, message.id)) return@inTransaction refused
            val oldRow = messageRows.placementOf(this, oldMessageID)
            val ownsOldRow = oldRow != null &&
                aliasIndex.isSameConversation(this, oldRow.conversationID, normalizedAliases)
            val isNowRead = isRead || (ownsOldRow && oldRow?.isRead == true)

            val newRow = messageRows.placementOf(this, message.id)
            if (newRow != null) {
                if (!aliasIndex.isSameConversation(this, newRow.conversationID, normalizedAliases)) {
                    return@inTransaction refused
                }
                if (isNowRead && !newRow.isRead) messageRows.markRead(this, message.id)
                return@inTransaction refused.copy(
                    orphanedMediaPaths = if (oldMessageID != message.id && ownsOldRow) {
                        messageRows.deleteDuplicate(this, oldMessageID)
                    } else {
                        emptySet()
                    }
                )
            }
            if (oldRow == null) return@inTransaction null
            if (!ownsOldRow) return@inTransaction refused

            val now = System.currentTimeMillis()
            aliasIndex.merge(
                db = this,
                targetConversationID = normalizedID,
                aliases = normalizedAliases,
                displayName = displayName,
                now = now
            )
            val result = messageRows.replace(
                this, oldMessageID, oldRow.arrivalSequence, normalizedID, message, isNowRead
            )
            aliasIndex.updateMetadata(this, normalizedID, displayName, now)
            result
        }
        return replaced ?: upsertMessage(normalizedID, aliases, displayName, message, isRead)
    }

    fun deleteMessage(messageID: String): Set<String> =
        writableDatabase.inTransaction { deletions.deleteMessage(this, messageID) }

    fun restoreConversation(
        conversationID: String,
        aliases: Set<String>,
        displayName: String?,
        messages: List<BitchatMessage>,
        readMessageIDs: Set<String>
    ): Set<String> {
        if (messages.isEmpty()) return emptySet()
        val now = System.currentTimeMillis()
        writableDatabase.inTransaction {
            aliasIndex.merge(
                db = this,
                targetConversationID = conversationID,
                aliases = aliases + conversationID,
                displayName = displayName,
                now = now
            )
            messages.forEach { message ->
                deletions.forget(this, message.id)
                messageRows.insertIfAbsent(
                    db = this,
                    message = message,
                    conversationID = conversationID,
                    isRead = message.id in readMessageIDs
                )
            }
            aliasIndex.updateMetadata(this, conversationID, displayName, now)
        }
        return pruneToRetentionLimits()
    }

    fun clearAll() {
        // Destroy the only usable copy of the history key before attempting filesystem cleanup.
        storageCipher.destroyKey()
        writableDatabase.inTransaction {
            delete("conversation_aliases", null, null)
            delete("message_attachments", null, null)
            delete("pending_media_deletions", null, null)
            delete("private_messages", null, null)
            delete("conversations", null, null)
            delete("deleted_private_messages", null, null)
            nearby.deleteAllLocked(this)
            execSQL("DELETE FROM sqlite_sequence WHERE name = 'private_messages'")
        }
        writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { }
        writableDatabase.rawQuery("PRAGMA incremental_vacuum", null).use { }
    }

    /**
     * Last-resort panic cleanup when [clearAll] throws: drop the encrypted database
     * files so a later reload cannot resurrect erased conversations (#699).
     */
    fun destroyStorage() {
        try {
            clearAll()
        } catch (error: Exception) {
            Log.e(TAG, "clearAll failed during destroyStorage; deleting database files", error)
        }
        try {
            close()
        } catch (_: Exception) { }
        applicationContext.deleteDatabase(databaseName)
    }

    fun pruneToRetentionLimits(): Set<String> {
        val db = writableDatabase
        val orphanedMediaPaths = db.inTransaction { retention.pruneToLimits(this) }
        db.rawQuery("PRAGMA incremental_vacuum(128)", null).use { }
        return orphanedMediaPaths
    }
}
