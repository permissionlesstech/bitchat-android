package com.bitchat.android.services

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import android.util.Log
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.canBecome
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Messages whose content is the path of a file. */
internal val MEDIA_MESSAGE_TYPES = setOf(
    BitchatMessageType.Audio,
    BitchatMessageType.Image,
    BitchatMessageType.File,
    BitchatMessageType.Video
)

internal class AttachmentCandidate(val pathHash: ByteArray, val canonicalPath: String)

internal inline fun <T> SQLiteDatabase.inTransaction(block: SQLiteDatabase.() -> T): T {
    beginTransaction()
    return try {
        val result = block()
        setTransactionSuccessful()
        result
    } finally {
        endTransaction()
    }
}

/** What the overview of a chat lists as shared. Voice notes are speech, not something to look up. */
internal val SHARED_MEDIA_TYPES =
    setOf(BitchatMessageType.Image, BitchatMessageType.Video, BitchatMessageType.File)

/**
 * Process-wide, serialized persistence for private conversations and the public mesh chat.
 *
 * Android's SQLite database is deliberately kept behind this small repository instead of leaking
 * cursors or database threading into the mesh and UI layers. Every mutation is queued on one
 * writer so a delete/merge followed by a newly arriving message is applied in the same order that
 * [AppStateStore] publishes it.
 */
class ConversationRepository constructor(
    context: Context,
    private val dispatcher: CoroutineDispatcher = Executors
        .newSingleThreadExecutor { runnable ->
            Thread(runnable, "conversation-store").apply { isDaemon = true }
        }
        .asCoroutineDispatcher(),
    databaseName: String = ConversationDatabase.DEFAULT_DATABASE_NAME,
    storageCipher: ConversationStorageCipher = AndroidConversationStorageCipher(),
    private val now: () -> Long = System::currentTimeMillis
) {
    companion object {
        private const val TAG = "ConversationRepository"
        private const val NEARBY_EXPIRY_CHECK_MS = 15 * 60 * 1000L

        @Volatile
        private var instance: ConversationRepository? = null

        fun getInstance(context: Context): ConversationRepository =
            instance ?: synchronized(this) {
                instance ?: ConversationRepository(context.applicationContext).also {
                    instance = it
                }
            }

        fun tryGetInstance(): ConversationRepository? = instance
    }

    private val applicationContext = context.applicationContext
    private val database = ConversationDatabase(
        context = applicationContext,
        databaseName = databaseName,
        storageCipher = storageCipher
    )
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val initialized = AtomicBoolean(false)
    private var nearbyRetentionJob: Job? = null
    private var isNearbyComplete = false

    /** Exists while something the user removed from the public chat may still be stored. */
    private val unfinishedRemoval = File(applicationContext.noBackupFilesDir, "$databaseName.nearby-removal")
    private val _storeState =
        MutableStateFlow<ConversationStoreState>(ConversationStoreState.Loading)
    val storeState: StateFlow<ConversationStoreState> = _storeState.asStateFlow()

    /**
     * Called on the writer with every unread message by conversation, after each write that may have
     * changed them. In the order of the writes, so the last call is always right.
     */
    @Volatile
    internal var onUnreadChanged: ((Map<String, Set<String>>) -> Unit)? = null

    private fun publishUnread() {
        val listener = onUnreadChanged ?: return
        try {
            listener(database.loadUnreadMessageIDs())
        } catch (error: Exception) {
            Log.e(TAG, "Unable to read unread messages: ${error.message}")
        }
    }

    fun initialize(onLoaded: (PersistedConversationSnapshot) -> Unit) {
        if (!initialized.compareAndSet(false, true)) return
        enqueueSnapshotLoad(pruneFirst = true, onLoaded = onLoaded)
    }

    /**
     * Re-reads persisted history even when this process already initialized the repository.
     *
     * This is required when the app's controlled shutdown cleared [AppStateStore], but Android
     * reused the still-running process when the user immediately reopened the UI.
     */
    fun reload(onLoaded: (PersistedConversationSnapshot) -> Unit) {
        enqueueSnapshotLoad(pruneFirst = false, onLoaded = onLoaded)
    }

    private fun enqueueSnapshotLoad(
        pruneFirst: Boolean,
        onLoaded: (PersistedConversationSnapshot) -> Unit
    ) {
        scope.launch {
            try {
                if (pruneFirst) {
                    deleteStoredMedia(database.pruneToRetentionLimits())
                    // An earlier process may have ended while a deletion could still be undone.
                    deletePendingMediaLocked(deletionID = null)
                    // Transfers live in memory, so none started by an earlier process is running.
                    database.failInterruptedTransfers()
                }
                onLoaded(database.loadInitialSnapshot())
                publishUnread()
                _storeState.value = ConversationStoreState.Ready
            } catch (error: Exception) {
                Log.e(TAG, "Unable to restore private conversations", error)
                _storeState.value = ConversationStoreState.Error(
                    error.message ?: "Unable to restore conversations"
                )
            }
        }
    }

    /**
     * Suspends until all persistence work queued before this call has finished.
     */
    suspend fun awaitPendingWrites() {
        withContext(dispatcher) { Unit }
    }

    suspend fun loadConversationAndWait(
        conversationID: String
    ): PersistedConversationSnapshot? = withContext(dispatcher) {
        try {
            database.loadConversation(conversationID)
        } catch (error: Exception) {
            Log.e(TAG, "Unable to load private conversation", error)
            _storeState.value = ConversationStoreState.Error(
                error.message ?: "Unable to load conversation"
            )
            null
        }
    }

    /** The photos, videos and files of a conversation in arrival order, without reading its other messages. */
    suspend fun loadPhotosAndFiles(conversationID: String): List<BitchatMessage> =
        withContext(dispatcher) {
            try {
                database.loadPhotosAndFiles(conversationID)
            } catch (error: Exception) {
                Log.e(TAG, "Unable to load photos and files: ${error.message}")
                emptyList()
            }
        }

    /** Queued at the call, not when awaited. Returns whether the message was not stored before. */
    fun upsertMessage(
        conversationID: String,
        aliases: Set<String>,
        displayName: String?,
        message: BitchatMessage,
        isRead: Boolean
    ): Deferred<Boolean> = scope.async {
        upsertMessageLocked(conversationID, aliases, displayName, message, isRead)
    }

    private fun upsertMessageLocked(
        conversationID: String,
        aliases: Set<String>,
        displayName: String?,
        message: BitchatMessage,
        isRead: Boolean
    ): Boolean = try {
        val result = database.upsertMessage(
            conversationID = conversationID,
            aliases = aliases,
            displayName = displayName,
            message = message,
            isRead = isRead
        )
        deleteStoredMedia(result.orphanedMediaPaths)
        publishUnread()
        _storeState.value = ConversationStoreState.Ready
        result.inserted
    } catch (error: Exception) {
        Log.e(TAG, "Unable to persist private message", error)
        _storeState.value = ConversationStoreState.Error(
            error.message ?: "Unable to save conversation"
        )
        false
    }

    fun updateDeliveryStatus(messageID: String, status: DeliveryStatus) {
        scope.launch {
            try {
                database.updateDeliveryStatus(messageID, status)
            } catch (error: Exception) {
                Log.e(TAG, "Unable to persist delivery status: ${error.message}")
            }
        }
    }

    /** [replaceMessageContentAndWait], queued behind the writes already under way. */
    fun replaceMessageContent(messageID: String, content: String) {
        scope.launch { replaceMessageContentAndWait(messageID, content) }
    }

    suspend fun replaceMessageContentAndWait(messageID: String, content: String): Boolean =
        withContext(dispatcher) {
            try {
                val result = database.replaceMessageContent(messageID, content)
                deleteStoredMedia(result.orphanedMediaPaths)
                publishUnread()
                result.replaced
            } catch (error: Exception) {
                Log.e(TAG, "Unable to persist message content: ${error.message}")
                false
            }
        }

    /** Queued at the call, not when awaited. Returns whether the change is stored. */
    fun setConversationRead(
        conversationID: String,
        aliases: Set<String>,
        isRead: Boolean,
        notShownMessageIDs: Set<String> = emptySet()
    ): Deferred<Boolean> = scope.async {
        try {
            database.setConversationRead(conversationID, aliases, isRead, notShownMessageIDs)
            publishUnread()
            true
        } catch (error: Exception) {
            Log.e(TAG, "Unable to update conversation read state", error)
            _storeState.value = ConversationStoreState.Error(
                error.message ?: "Unable to update conversation"
            )
            false
        }
    }

    fun mergeAliases(targetConversationID: String, aliases: Set<String>) {
        scope.launch {
            try {
                database.mergeAliases(targetConversationID, aliases)
                publishUnread()
            } catch (error: Exception) {
                Log.e(TAG, "Unable to merge conversation aliases: ${error.message}")
            }
        }
    }

    fun updateConversationIdentity(
        conversationID: String,
        aliases: Set<String>,
        displayName: String
    ) {
        scope.launch {
            try {
                database.updateConversationIdentity(conversationID, aliases, displayName)
                publishUnread()
            } catch (error: Exception) {
                Log.e(TAG, "Unable to persist conversation identity: ${error.message}")
            }
        }
    }

    fun deleteConversation(conversationID: String, aliases: Set<String>) {
        scope.launch {
            deleteConversationLocked(conversationID, aliases)
        }
    }

    /**
     * Deletes a conversation that [restoreConversationAndWait] may still bring back. Its photos,
     * voice notes and files therefore stay on disk until [deletePendingMedia] is called with the
     * same [deletionID]. Returns what a restore needs besides the messages, or null if the
     * conversation could not be deleted.
     */
    suspend fun deleteConversationKeepingMediaAndWait(
        conversationID: String,
        aliases: Set<String>,
        deletionID: String
    ): KeptConversationState? = withContext(dispatcher) {
        val state = try {
            KeptConversationState(writtenTo = database.isWrittenTo(aliases + conversationID))
        } catch (error: Exception) {
            Log.e(TAG, "Unable to read the conversation to delete: ${error.message}")
            return@withContext null
        }
        state.takeIf {
            deleteConversationLocked(conversationID, aliases, pendingDeletionID = deletionID)
        }
    }

    /**
     * Deletes the files kept by [deleteConversationKeepingMediaAndWait] for [deletionID], except
     * any that a message, or another deletion that can still be undone, uses.
     */
    fun deletePendingMedia(deletionID: String) {
        scope.launch {
            try {
                deletePendingMediaLocked(deletionID)
            } catch (error: Exception) {
                Log.e(TAG, "Unable to delete media of a deleted conversation: ${error.message}")
            }
        }
    }

    /** The files go before the record of them, so a crash in between leaves them to the next start. */
    private fun deletePendingMediaLocked(deletionID: String?) {
        deleteStoredMedia(database.pendingMediaDeletions(deletionID))
        database.forgetPendingMediaDeletions(deletionID)
    }

    suspend fun restoreConversationAndWait(
        conversationID: String,
        aliases: Set<String>,
        displayName: String?,
        messages: List<BitchatMessage>,
        readMessageIDs: Set<String>,
        writtenTo: Boolean
    ): Boolean = withContext(dispatcher) {
        try {
            deleteStoredMedia(
                database.restoreConversation(
                    conversationID,
                    aliases,
                    displayName,
                    messages,
                    readMessageIDs,
                    writtenTo
                )
            )
            publishUnread()
            _storeState.value = ConversationStoreState.Ready
            true
        } catch (error: Exception) {
            Log.e(TAG, "Unable to restore deleted conversation", error)
            _storeState.value = ConversationStoreState.Error(
                error.message ?: "Unable to restore conversation"
            )
            false
        }
    }

    private fun deleteConversationLocked(
        conversationID: String,
        aliases: Set<String>,
        pendingDeletionID: String? = null
    ): Boolean = try {
        deleteStoredMedia(database.deleteConversation(conversationID, aliases, pendingDeletionID))
        publishUnread()
        _storeState.value = ConversationStoreState.Ready
        true
    } catch (error: Exception) {
        Log.e(TAG, "Unable to delete private conversation", error)
        _storeState.value = ConversationStoreState.Error(
            error.message ?: "Unable to delete conversation"
        )
        false
    }

    /** Gives a stored message a new ID and content without moving it in the conversation. */
    fun replaceMessage(
        oldMessageID: String,
        conversationID: String,
        aliases: Set<String>,
        displayName: String?,
        message: BitchatMessage,
        isRead: Boolean
    ) {
        scope.launch {
            try {
                val result = database.replaceMessage(
                    oldMessageID, conversationID, aliases, displayName, message, isRead
                )
                deleteStoredMedia(result.orphanedMediaPaths)
                publishUnread()
                _storeState.value = ConversationStoreState.Ready
            } catch (error: Exception) {
                Log.e(TAG, "Unable to replace private message", error)
                _storeState.value = ConversationStoreState.Error(
                    error.message ?: "Unable to save conversation"
                )
            }
        }
    }

    fun deleteMessage(messageID: String) {
        scope.launch {
            try {
                deleteStoredMedia(database.deleteMessage(messageID))
                publishUnread()
            } catch (error: Exception) {
                Log.e(TAG, "Unable to delete private message: ${error.message}")
            }
        }
    }

    /**
     * Drains earlier writes and completes the database wipe before returning.
     *
     * Panic mode uses this stronger variant so identity regeneration and transport restart cannot
     * race an outstanding message insert or an unfinished conversation deletion.
     */
    suspend fun clearAllAndWait(): Boolean = withContext(dispatcher) {
        try {
            database.clearAll()
            unfinishedRemoval.delete()
            _storeState.value = ConversationStoreState.Ready
            true
        } catch (error: Exception) {
            Log.e(TAG, "Unable to synchronously clear private conversations", error)
            database.destroyStorage()
            _storeState.value = ConversationStoreState.Error(
                error.message ?: "Unable to erase conversations"
            )
            false
        }
    }

    // MARK: - Public mesh chat

    /** Reads the stored public chat. Always calls [onLoaded], with nothing if it cannot be read. */
    fun loadNearby(onLoaded: (NearbySnapshot) -> Unit) {
        scope.launch {
            var snapshot = NearbySnapshot(emptyList(), emptySet(), isComplete = false)
            changeNearby("load") {
                if (unfinishedRemoval.exists()) {
                    deleteStoredMedia(clear(emptySet(), now()).orphanedMediaPaths)
                    unfinishedRemoval.delete()
                }
                val (loaded, change) = load(now())
                snapshot = loaded
                change
            }
            isNearbyComplete = snapshot.isComplete
            onLoaded(snapshot)
            keepNearbyRetention()
        }
    }

    /** Keeps the place in the order of arrival for a stream that is stored once it ended. */
    fun reserveNearby(messageID: String) {
        scope.launch {
            changeNearby("reserve") {
                reserve(messageID)
                NearbyChange()
            }
        }
    }

    /** [onEvicted] names messages whose files had to go to make room for this one. */
    fun recordNearby(message: BitchatMessage, onEvicted: (Set<String>) -> Unit) {
        scope.launch {
            val change = changeNearby("save") { record(message, now()) }
            change?.evictedMessageIDs?.takeIf { it.isNotEmpty() }?.let(onEvicted)
        }
    }

    /** Removes messages and their files. [forgottenKeys] stay hidden if a peer sends them again. */
    fun forgetNearby(messageIDs: Set<String>, forgottenKeys: Set<String> = emptySet()) {
        scope.launch { removeNearby { forget(messageIDs, forgottenKeys, now()) } }
    }

    fun clearNearby(forgottenKeys: Set<String>) {
        scope.launch { removeNearby { clear(forgottenKeys, now()) } }
    }

    /**
     * Hands the messages of the sync archive to [onImported] that the history takes over. While
     * the history cannot be read, that is all of them, so that at least they are shown.
     */
    fun importNearby(messages: List<BitchatMessage>, onImported: (List<BitchatMessage>) -> Unit) {
        scope.launch {
            var imported = if (isNearbyComplete) emptyList() else messages
            if (isNearbyComplete) changeNearby("import") {
                imported = importArchived(messages, now())
                NearbyChange()
            }
            if (imported.isNotEmpty()) onImported(imported)
        }
    }

    /** Deletes the file of a message that was not let in, unless a stored one uses it as well. */
    fun deleteUnusedMedia(message: BitchatMessage) {
        scope.launch { changeNearby("clean up") { unusedMedia(message) } }
    }

    /** What the user removed must not return, so if it cannot be deleted the next start clears all. */
    private inline fun removeNearby(change: NearbyHistory.() -> NearbyChange) {
        if (changeNearby("remove", change) == null) {
            runCatching { unfinishedRemoval.createNewFile() }
                .onFailure { Log.e(TAG, "Unable to note a removal: ${it.message}") }
        }
    }

    private inline fun changeNearby(
        action: String,
        change: NearbyHistory.() -> NearbyChange
    ): NearbyChange? = try {
        database.nearby.change().also { deleteStoredMedia(it.orphanedMediaPaths) }
    } catch (error: Exception) {
        Log.e(TAG, "Unable to $action public messages: ${error.message}")
        null
    }

    private fun keepNearbyRetention() {
        if (nearbyRetentionJob?.isActive == true) return
        nearbyRetentionJob = scope.launch {
            while (true) {
                delay(NEARBY_EXPIRY_CHECK_MS)
                changeNearby("expire") {
                    expire(now())
                    NearbyChange()
                }
            }
        }
    }

    private fun deleteStoredMedia(paths: Collection<String>) {
        if (paths.isEmpty()) return
        com.bitchat.android.features.file.FileUtils.deleteStoredMediaPaths(
            applicationContext,
            paths
        )
    }

    fun closeForTest() {
        nearbyRetentionJob?.cancel()
        database.close()
    }
}

sealed interface ConversationStoreState {
    data object Loading : ConversationStoreState
    data object Ready : ConversationStoreState
    data class Error(val message: String) : ConversationStoreState
}

internal data class ConversationUpsertResult(
    val inserted: Boolean,
    val orphanedMediaPaths: Set<String>
)

internal data class ConversationContentReplacement(
    val replaced: Boolean,
    val orphanedMediaPaths: Set<String>
)

data class PersistedConversationSnapshot(
    val chats: Map<String, List<BitchatMessage>>,
    val arrivalOrder: List<String>,
    val deletedMessageIDs: Set<String>,
    val displayNames: Map<String, String> = emptyMap(),
    val receivedAtByMessageID: Map<String, Long> = emptyMap(),
    val arrivalSequenceByMessageID: Map<String, Long> = emptyMap()
)

/** What a deleted conversation's messages do not tell, for a restore. */
data class KeptConversationState(
    /** Whether we ever wrote there, even if none of our messages are left. */
    val writtenTo: Boolean
)

data class KnownContacts(
    /** Every ID under which a conversation with a favorite or verified person may be stored. */
    val conversationIDs: Set<String>,
    /** False if some could not be looked up, so that a missing ID does not mean a stranger. */
    val isComplete: Boolean
)

/**
 * Tells the people we chose to talk to from strangers, who only get part of the storage.
 *
 * Messages are stored and deleted from the start of the process on, so the answers may only need
 * the given context, not a running mesh or anything else that is set up later.
 */
internal interface ConversationTrust {
    /** Whether we wrote [message]. Must not rely on anything a sender can choose, like a name. */
    fun isOwnMessage(context: Context, message: BitchatMessage): Boolean

    fun knownContacts(context: Context): KnownContacts
}

/**
 * Versioned SQLite schema for bounded private-message history.
 *
 * Conversation rows are intentionally tiny and remain until explicit deletion. Message rows are
 * bounded by per-conversation, global-row, and payload-byte limits. Media bytes stay in the app's
 * existing media storage; SQLite only stores the message metadata/path already present in content.
 *
 * Anyone nearby can send messages, so what makes room for new ones is not only age: once a global
 * limit is reached, unread messages, and messages of strangers, may each keep a quarter of it. A
 * stranger is someone we neither wrote to nor made a favorite nor verified; that goes for a group
 * we never wrote in as well.
 */
internal class ConversationDatabase(
    context: Context,
    databaseName: String = DEFAULT_DATABASE_NAME,
    private val maxMessagesPerConversation: Int = MAX_MESSAGES_PER_CONVERSATION,
    private val maxMessagesTotal: Int = MAX_MESSAGES_TOTAL,
    private val maxPayloadBytes: Long = MAX_PAYLOAD_BYTES,
    private val maxMediaBytes: Long = MAX_MEDIA_BYTES,
    private val storageCipher: ConversationStorageCipher =
        AndroidConversationStorageCipher(),
    private val trust: ConversationTrust = ContactDirectory
) : SQLiteOpenHelper(context, databaseName, null, DATABASE_VERSION) {

    companion object {
        private const val TAG = "ConversationDatabase"
        const val MAX_MESSAGES_PER_CONVERSATION = 1_000
        const val MAX_MESSAGES_TOTAL = 20_000
        const val MAX_PAYLOAD_BYTES = 32L * 1024L * 1024L
        const val MAX_MEDIA_BYTES = 256L * 1024L * 1024L

        internal const val DEFAULT_DATABASE_NAME = "private_conversations.db"
        internal const val DATABASE_VERSION = 7
        private const val PRUNE_INTERVAL = 64
        private const val PARTIALLY_DELIVERED_TYPE = 6
        private const val PRUNE_BATCH_SIZE = 256
        private const val SHARE_DIVISOR = 4

        /** That a message is not the latest of its conversation. */
        private const val HAS_NEWER =
            "EXISTS (SELECT 1 FROM private_messages AS newer " +
                "WHERE newer.conversation_id = candidate.conversation_id " +
                "AND newer.arrival_sequence > candidate.arrival_sequence)"
        private const val FROM_STRANGER =
            "candidate.conversation_id IN (SELECT conversation_id FROM conversations " +
                "WHERE written_to = 0 AND is_contact = 0)"
        private const val IN_OPENED_CONVERSATION =
            "candidate.conversation_id IN (SELECT conversation_id FROM private_messages " +
                "WHERE is_read = 1)"

        private val UNREAD = PruneShare(
            condition = "candidate.is_read = 0",
            order = "$FROM_STRANGER DESC, $IN_OPENED_CONVERSATION ASC, $HAS_NEWER DESC, " +
                "candidate.arrival_sequence ASC"
        )
        private val STRANGERS = PruneShare(
            condition = FROM_STRANGER,
            order = "$HAS_NEWER DESC, candidate.is_read DESC, candidate.arrival_sequence ASC"
        )

        /** How many of the [limit] messages of a full conversation may be unread. */
        fun maxUnreadPerConversation(limit: Int): Int = (limit / 2).coerceAtLeast(1)
    }

    private val applicationContext = context.applicationContext
    private var writesSinceGlobalPrune = 0

    /** The public chat keeps its own tables, so what strangers send cannot push out a private message. */
    val nearby = NearbyHistory(this, storageCipher, maxMediaBytes)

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

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE conversations (
                conversation_id TEXT COLLATE NOCASE PRIMARY KEY NOT NULL,
                display_name TEXT,
                display_name_ciphertext BLOB,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                written_to INTEGER NOT NULL DEFAULT 0,
                is_contact INTEGER NOT NULL DEFAULT 0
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

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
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
                MESSAGE_COLUMNS,
                null,
                null,
                null,
                null,
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    registerAttachmentLocked(db, cursor.toMessage())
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
        if (version == 6) {
            db.execSQL(
                "ALTER TABLE conversations ADD COLUMN written_to INTEGER NOT NULL DEFAULT 0"
            )
            db.execSQL(
                "ALTER TABLE conversations ADD COLUMN is_contact INTEGER NOT NULL DEFAULT 0"
            )
            // Who wrote a message is encrypted. Ours were always stored as read, so this includes
            // every conversation we wrote in, and those we have at least opened.
            db.execSQL(
                """
                UPDATE conversations SET written_to = 1 WHERE conversation_id IN (
                    SELECT conversation_id FROM private_messages WHERE is_read = 1
                )
                """.trimIndent()
            )
            version = 7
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
                            encryptText(displayName, conversationDisplayNameAad(conversationID))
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
            LEGACY_MESSAGE_COLUMNS,
            null,
            null,
            null,
            null,
            "arrival_sequence ASC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val message = cursor.toLegacyMessage()
                db.update(
                    "private_messages",
                    ContentValues().apply {
                        put(
                            "payload_ciphertext",
                            encryptMessagePayload(message)
                        )
                        scrubLegacyPayloadColumns(this)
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

    fun loadSnapshot(): PersistedConversationSnapshot {
        return loadMessages(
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
    fun loadInitialSnapshot(): PersistedConversationSnapshot {
        return loadMessages(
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

    fun loadConversation(conversationID: String): PersistedConversationSnapshot {
        val resolved = resolveStoredConversationLocked(readableDatabase, conversationID)
        return loadMessages(
            selection = "conversation_id = ? COLLATE NOCASE",
            selectionArgs = arrayOf(resolved),
            orderBy = "arrival_sequence ASC",
            displayNameConversationID = resolved
        )
    }

    fun loadPhotosAndFiles(conversationID: String): List<BitchatMessage> =
        readableDatabase.query(
            "private_messages",
            MESSAGE_COLUMNS,
            "conversation_id = ? COLLATE NOCASE AND message_type IN (${SHARED_MEDIA_TYPES.joinToString { "?" }})",
            arrayOf(
                resolveStoredConversationLocked(readableDatabase, conversationID),
                *SHARED_MEDIA_TYPES.map { it.ordinal.toString() }.toTypedArray()
            ),
            null,
            null,
            "arrival_sequence ASC"
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.toMessage()) }
        }

    private fun loadMessages(
        selection: String?,
        selectionArgs: Array<String>?,
        orderBy: String,
        displayNameConversationID: String?
    ): PersistedConversationSnapshot {
        val chats = linkedMapOf<String, MutableList<BitchatMessage>>()
        val arrivalOrder = mutableListOf<String>()
        val receivedAtByMessageID = linkedMapOf<String, Long>()
        val arrivalSequenceByMessageID = linkedMapOf<String, Long>()
        readableDatabase.query(
            "private_messages",
            MESSAGE_COLUMNS,
            selection,
            selectionArgs,
            null,
            null,
            orderBy
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val conversationID = cursor.string("conversation_id")
                val message = cursor.toMessage()
                chats.getOrPut(conversationID) { mutableListOf() }.add(message)
                arrivalOrder.add(message.id)
                receivedAtByMessageID[message.id] = cursor.long("received_at")
                arrivalSequenceByMessageID[message.id] = cursor.long("arrival_sequence")
            }
        }
        return PersistedConversationSnapshot(
            chats = chats.mapValues { it.value.toList() },
            arrivalOrder = arrivalOrder,
            deletedMessageIDs = loadDeletedMessageIDs(),
            displayNames = loadConversationDisplayNames(displayNameConversationID),
            receivedAtByMessageID = receivedAtByMessageID,
            arrivalSequenceByMessageID = arrivalSequenceByMessageID
        )
    }

    private fun loadConversationDisplayNames(
        conversationID: String?
    ): Map<String, String> {
        val selection = conversationID?.let { "conversation_id = ? COLLATE NOCASE" }
        val selectionArgs = conversationID?.let { arrayOf(it) }
        return readableDatabase.query(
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
                    val encryptedColumn =
                        cursor.getColumnIndexOrThrow("display_name_ciphertext")
                    val encryptedName = if (cursor.isNull(encryptedColumn)) {
                        null
                    } else {
                        cursor.getBlob(encryptedColumn)
                    }
                    val displayName = encryptedName?.let {
                        storageCipher.decrypt(
                            it,
                            conversationDisplayNameAad(storedConversationID)
                        ).toString(Charsets.UTF_8)
                    } ?: cursor.nullableString("display_name")
                    displayName
                        ?.takeIf(String::isNotBlank)
                        ?.let { put(storedConversationID, it) }
                }
            }
        }
    }

    private fun loadDeletedMessageIDs(): Set<String> {
        readableDatabase.query(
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

    fun loadUnreadMessageIDs(): Map<String, Set<String>> =
        readableDatabase.rawQuery(
            "SELECT conversation_id, message_id FROM private_messages WHERE is_read = 0",
            null
        ).use { cursor ->
            buildMap<String, MutableSet<String>> {
                while (cursor.moveToNext()) {
                    getOrPut(cursor.getString(0)) { mutableSetOf() }.add(cursor.getString(1))
                }
            }
        }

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
        val now = System.currentTimeMillis()
        val orphanedMediaPaths = linkedSetOf<String>()
        var messageInserted = false
        writableDatabase.inTransaction {
            if (isDeletedMessageLocked(this, message.id)) return@inTransaction
            mergeAliasesLocked(
                db = this,
                targetConversationID = normalizedID,
                aliases = aliases + normalizedID,
                displayName = displayName,
                now = now
            )
            val values = message.toContentValues(normalizedID, isRead)
            val inserted = insertWithOnConflict(
                "private_messages",
                null,
                values,
                SQLiteDatabase.CONFLICT_IGNORE
            )
            messageInserted = inserted != -1L
            if (inserted != -1L) {
                registerAttachmentLocked(this, message)
                markWrittenToLocked(this, normalizedID, message)
            }
            if (inserted == -1L) {
                val existingConversation = rawQuery(
                    "SELECT conversation_id, is_read FROM private_messages WHERE message_id = ?",
                    arrayOf(message.id)
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.string("conversation_id") to cursor.boolean("is_read")
                    } else {
                        null
                    }
                }
                if (existingConversation != null) {
                    val canonicalExisting = resolveStoredConversationLocked(
                        this,
                        existingConversation.first
                    )
                    if (!canonicalExisting.equals(normalizedID, ignoreCase = true)) {
                        mergeAliasesLocked(
                            db = this,
                            targetConversationID = normalizedID,
                            aliases = aliases + canonicalExisting,
                            displayName = displayName,
                            now = now
                        )
                    }
                    if (isRead && !existingConversation.second) {
                        update(
                            "private_messages",
                            ContentValues().apply { put("is_read", 1) },
                            "message_id = ?",
                            arrayOf(message.id)
                        )
                    }
                }
            }
            updateConversationMetadataLocked(this, normalizedID, displayName, now)
            orphanedMediaPaths += pruneConversationLocked(this, normalizedID)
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
        val interrupted = DeliveryStatus.Failed("interrupted")
        writableDatabase.inTransaction {
            val messages = rawQuery(
                "SELECT ${MESSAGE_COLUMNS.joinToString(",")} " +
                    "FROM private_messages WHERE delivery_type = ?",
                arrayOf(PARTIALLY_DELIVERED_TYPE.toString())
            ).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.toMessage()) }
            }
            messages.forEach { message ->
                update(
                    "private_messages",
                    ContentValues().apply {
                        putAll(deliveryValues(interrupted, includeSensitiveText = false))
                        put(
                            "payload_ciphertext",
                            encryptMessagePayload(message.copy(deliveryStatus = interrupted))
                        )
                    },
                    "message_id = ?",
                    arrayOf(message.id)
                )
            }
        }
    }

    /**
     * Points a message at new content, such as a just-downloaded media file. That file adds media
     * bytes no insert accounted for, so the retention limits are enforced right away.
     * `replaced` is false if the message does not exist (any more).
     */
    fun replaceMessageContent(messageID: String, content: String): ConversationContentReplacement {
        val replaced = writableDatabase.inTransaction {
            val current = rawQuery(
                "SELECT ${MESSAGE_COLUMNS.joinToString(",")} " +
                    "FROM private_messages WHERE message_id = ?",
                arrayOf(messageID)
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.toMessage() else null
            } ?: return@inTransaction false
            val replacement = current.copy(content = content)
            update(
                "private_messages",
                ContentValues().apply {
                    put("payload_ciphertext", encryptMessagePayload(replacement))
                },
                "message_id = ?",
                arrayOf(messageID)
            )
            registerAttachmentLocked(this, replacement)
            true
        }
        return ConversationContentReplacement(
            replaced = replaced,
            orphanedMediaPaths = if (replaced) pruneToRetentionLimits() else emptySet()
        )
    }

    fun updateDeliveryStatus(messageID: String, status: DeliveryStatus) {
        val db = writableDatabase
        var found = false
        val existing = db.rawQuery(
            """
            SELECT ${MESSAGE_COLUMNS.joinToString(",")}
            FROM private_messages WHERE message_id = ?
            """.trimIndent(),
            arrayOf(messageID)
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                found = true
                cursor.toMessage().deliveryStatus
            } else {
                null
            }
        }

        if (!found) return
        if (!existing.canBecome(status)) return
        db.inTransaction {
            val current = rawQuery(
                "SELECT ${MESSAGE_COLUMNS.joinToString(",")} " +
                    "FROM private_messages WHERE message_id = ?",
                arrayOf(messageID)
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.toMessage() else null
            } ?: return@inTransaction
            update(
                "private_messages",
                ContentValues().apply {
                    putAll(deliveryValues(status, includeSensitiveText = false))
                    put(
                        "payload_ciphertext",
                        encryptMessagePayload(current.copy(deliveryStatus = status))
                    )
                },
                "message_id = ?",
                arrayOf(messageID)
            )
        }
    }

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
            val resolved = resolveStoredConversationLocked(this, conversationID)
            if (isRead) {
                val stored = aliases.mapTo(mutableSetOf(resolved)) {
                    resolveStoredConversationLocked(this, it)
                }
                val notShown = notShownMessageIDs.joinToString(",") { "?" }
                stored.forEach {
                    update(
                        "private_messages",
                        ContentValues().apply { put("is_read", 1) },
                        "conversation_id = ? COLLATE NOCASE AND is_read = 0 " +
                            "AND message_id NOT IN ($notShown)",
                        arrayOf(it, *notShownMessageIDs.toTypedArray())
                    )
                }
            } else {
                val messageID = messageToMarkUnreadLocked(this, resolved) ?: return@inTransaction
                update(
                    "private_messages",
                    ContentValues().apply { put("is_read", 0) },
                    "message_id = ?",
                    arrayOf(messageID)
                )
            }
        }
    }

    private fun messageToMarkUnreadLocked(db: SQLiteDatabase, conversationID: String): String? =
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
                val message = cursor.toMessage()
                if (message.author == MessageAuthor.Other && !MessageReactionCodec.isReaction(message)) {
                    return message.id
                }
                latestID = latestID ?: message.id
            }
            latestID
        }

    fun mergeAliases(targetConversationID: String, aliases: Set<String>) {
        if (targetConversationID.isBlank()) return
        writableDatabase.inTransaction {
            mergeAliasesLocked(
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
            mergeAliasesLocked(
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
            val ids = linkedSetOf<String>()
            (aliases + conversationID).forEach { value ->
                ids.add(resolveStoredConversationLocked(this, value))
                ids.add(value)
            }
            ids.filter { it.isNotBlank() }.forEach { id ->
                execSQL(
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
                    queryMessageIDsLocked(this, id)
                }
            val attachmentCandidates = attachmentCandidatesLocked(this, messageIDs)
            ids.filter { it.isNotBlank() }.forEach { id ->
                delete(
                    "conversations",
                    "conversation_id = ? COLLATE NOCASE",
                    arrayOf(id)
                )
            }
            pruneDeletedMessageIDsLocked(this)
            val orphanedPaths = unreferencedAttachmentPathsLocked(this, attachmentCandidates)
            if (pendingDeletionID != null) {
                orphanedPaths.forEach { path ->
                    rememberPendingMediaDeletionLocked(this, pendingDeletionID, path)
                }
                emptySet()
            } else {
                orphanedPaths
            }
        }

    /** Whether we ever wrote in the conversation stored under any of [conversationIDs]. */
    fun isWrittenTo(conversationIDs: Set<String>): Boolean = writableDatabase.inTransaction {
        conversationIDs.filter(String::isNotBlank).any { value ->
            rawQuery(
                "SELECT 1 FROM conversations WHERE conversation_id = ? AND written_to = 1",
                arrayOf(resolveStoredConversationLocked(this, value))
            ).use { it.moveToFirst() }
        }
    }

    /**
     * The files [deleteConversation] kept for [deletionID] that nothing else uses: no message and
     * no other deletion that can still be undone. With a null [deletionID], as on start, when no
     * deletion can be undone any more, the files of every deletion that no message uses.
     */
    fun pendingMediaDeletions(deletionID: String?): Set<String> = writableDatabase.inTransaction {
        val candidates = query(
            "pending_media_deletions",
            arrayOf("path_hash", "path_ciphertext"),
            deletionID?.let { "deletion_id = ?" },
            deletionID?.let { arrayOf(it) },
            null, null, null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val pathHash = cursor.getBlob(0)
                    val path = runCatching {
                        storageCipher
                            .decrypt(cursor.getBlob(1), pendingMediaPathAad(pathHash))
                            .toString(Charsets.UTF_8)
                    }.getOrNull() ?: continue
                    add(AttachmentCandidate(pathHash = pathHash, canonicalPath = path))
                }
            }
        }
        if (deletionID != null) {
            unreferencedAttachmentPathsLocked(this, candidates, ignoredDeletionID = deletionID)
        } else {
            candidates
                .filterNot { attachmentInUseLocked(this, it.pathHash, countPending = false) }
                .mapTo(linkedSetOf(), AttachmentCandidate::canonicalPath)
        }
    }

    /** Forgets what [deleteConversation] kept for [deletionID], or for every deletion. */
    fun forgetPendingMediaDeletions(deletionID: String?) {
        writableDatabase.delete(
            "pending_media_deletions",
            deletionID?.let { "deletion_id = ?" },
            deletionID?.let { arrayOf(it) }
        )
    }

    internal fun rememberPendingMediaDeletionLocked(
        db: SQLiteDatabase,
        deletionID: String,
        path: String
    ) {
        val pathBytes = path.toByteArray(Charsets.UTF_8)
        val pathHash = MessageDigest.getInstance("SHA-256").digest(pathBytes)
        db.insertWithOnConflict(
            "pending_media_deletions",
            null,
            ContentValues().apply {
                put("deletion_id", deletionID)
                put("path_hash", pathHash)
                put(
                    "path_ciphertext",
                    storageCipher.encrypt(pathBytes, pendingMediaPathAad(pathHash))
                )
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    /**
     * Stores [message] in the place of [oldMessageID], keeping its arrival position, so a message
     * that learns its shared ID does not move to the end of the conversation. It stays read if the
     * old row was, or if [isRead] says so. Falls back to a plain upsert when the old row is gone or
     * the new ID is already stored.
     */
    fun replaceMessage(
        oldMessageID: String,
        conversationID: String,
        aliases: Set<String>,
        displayName: String?,
        message: BitchatMessage,
        isRead: Boolean
    ): ConversationUpsertResult {
        val normalizedID = conversationID.trim()
        var isNowRead = isRead
        val replaced = writableDatabase.inTransaction {
            if (normalizedID.isBlank() || isDeletedMessageLocked(this, message.id)) {
                return@inTransaction null
            }
            val sequence = rawQuery(
                "SELECT arrival_sequence, is_read FROM private_messages WHERE message_id = ?",
                arrayOf(oldMessageID)
            ).use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                isNowRead = isNowRead || cursor.boolean("is_read")
                cursor.getLong(0)
            } ?: return@inTransaction null
            val newIDStored = rawQuery(
                "SELECT 1 FROM private_messages WHERE message_id = ?",
                arrayOf(message.id)
            ).use { it.moveToFirst() }
            if (newIDStored) return@inTransaction null

            val attachmentCandidates = attachmentCandidatesLocked(this, listOf(oldMessageID))
            delete("private_messages", "message_id = ?", arrayOf(oldMessageID))
            val values = message.toContentValues(normalizedID, isNowRead)
                .apply { put("arrival_sequence", sequence) }
            insertOrThrow("private_messages", null, values)
            registerAttachmentLocked(this, message)
            markWrittenToLocked(this, normalizedID, message)
            ConversationUpsertResult(
                inserted = true,
                orphanedMediaPaths = unreferencedAttachmentPathsLocked(this, attachmentCandidates)
            )
        }
        return replaced
            ?: upsertMessage(normalizedID, aliases, displayName, message, isNowRead).let { result ->
                result.copy(
                    orphanedMediaPaths = result.orphanedMediaPaths + deleteMessage(oldMessageID)
                )
            }
    }

    fun deleteMessage(messageID: String): Set<String> =
        writableDatabase.inTransaction {
            val attachmentCandidates = attachmentCandidatesLocked(this, listOf(messageID))
            insertWithOnConflict(
                "deleted_private_messages",
                null,
                ContentValues().apply {
                    put("message_id", messageID)
                    put("deleted_at", System.currentTimeMillis())
                },
                SQLiteDatabase.CONFLICT_REPLACE
            )
            delete("private_messages", "message_id = ?", arrayOf(messageID))
            delete(
                "conversations",
                """
                NOT EXISTS (
                    SELECT 1 FROM private_messages
                    WHERE private_messages.conversation_id = conversations.conversation_id
                )
                """.trimIndent(),
                null
            )
            pruneDeletedMessageIDsLocked(this)
            unreferencedAttachmentPathsLocked(this, attachmentCandidates)
        }

    fun restoreConversation(
        conversationID: String,
        aliases: Set<String>,
        displayName: String?,
        messages: List<BitchatMessage>,
        readMessageIDs: Set<String>,
        writtenTo: Boolean
    ): Set<String> {
        if (messages.isEmpty()) return emptySet()
        val now = System.currentTimeMillis()
        writableDatabase.inTransaction {
            mergeAliasesLocked(
                db = this,
                targetConversationID = conversationID,
                aliases = aliases + conversationID,
                displayName = displayName,
                now = now
            )
            messages.forEach { message ->
                delete(
                    "deleted_private_messages",
                    "message_id = ?",
                    arrayOf(message.id)
                )
                val inserted = insertWithOnConflict(
                    "private_messages",
                    null,
                    message.toContentValues(
                        conversationID = conversationID,
                        isRead = message.id in readMessageIDs
                    ),
                    SQLiteDatabase.CONFLICT_IGNORE
                )
                if (inserted != -1L) {
                    registerAttachmentLocked(this, message)
                    markWrittenToLocked(this, conversationID, message)
                }
            }
            if (writtenTo) markWrittenToLocked(this, conversationID)
            updateConversationMetadataLocked(this, conversationID, displayName, now)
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
        val orphanedMediaPaths = linkedSetOf<String>()
        db.inTransaction {
            rawQuery(
                "SELECT conversation_id FROM conversations",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    orphanedMediaPaths += pruneConversationLocked(this, cursor.getString(0))
                }
            }

            var usage = storageUsageLocked(this)
            if (usage.total.exceedsAny(limits)) {
                refreshContactsLocked(this)
                usage = storageUsageLocked(this)
            }
            while (usage.total.exceedsAny(limits)) {
                val candidates = pruneShareLocked(this, usage.total, usage.unread, UNREAD)
                    .ifEmpty { pruneShareLocked(this, usage.total, usage.strangers, STRANGERS) }
                    .ifEmpty { pruneOldestLocked(this, usage.total) }
                if (candidates.isEmpty()) break
                orphanedMediaPaths += deleteMessagesLocked(this, candidates)
                deleteEmptyConversationsLocked(this)
                usage = storageUsageLocked(this)
            }
        }
        db.rawQuery("PRAGMA incremental_vacuum(128)", null).use { }
        return orphanedMediaPaths
    }

    private fun mergeAliasesLocked(
        db: SQLiteDatabase,
        targetConversationID: String,
        aliases: Set<String>,
        displayName: String?,
        now: Long
    ) {
        val normalizedAliases = aliases
            .map(String::trim)
            .filter(String::isNotBlank)
            .toSet()
        val sourceIDs = normalizedAliases
            .mapTo(linkedSetOf()) { resolveStoredConversationLocked(db, it) }
            .plus(
                db.queryValues(
                    table = "conversation_aliases",
                    resultColumn = "conversation_id",
                    selectionValues = normalizedAliases
                )
            )
        val effectiveDisplayName = displayName
            ?: (listOf(targetConversationID) + sourceIDs + normalizedAliases)
                .asSequence()
                .mapNotNull { storedConversationDisplayNameLocked(db, it) }
                .firstOrNull()
        ensureConversationLocked(db, targetConversationID, effectiveDisplayName, now)

        sourceIDs
            .filterNot { it.equals(targetConversationID, ignoreCase = true) }
            .forEach { sourceID ->
                db.update(
                    "private_messages",
                    ContentValues().apply { put("conversation_id", targetConversationID) },
                    "conversation_id = ? COLLATE NOCASE",
                    arrayOf(sourceID)
                )
                db.update(
                    "conversation_aliases",
                    ContentValues().apply { put("conversation_id", targetConversationID) },
                    "conversation_id = ? COLLATE NOCASE",
                    arrayOf(sourceID)
                )
                db.execSQL(
                    """
                    UPDATE conversations SET written_to = 1
                    WHERE conversation_id = ? AND EXISTS (
                        SELECT 1 FROM conversations AS source
                        WHERE source.conversation_id = ? AND source.written_to = 1
                    )
                    """.trimIndent(),
                    arrayOf(targetConversationID, sourceID)
                )
                db.delete(
                    "conversations",
                    "conversation_id = ? COLLATE NOCASE",
                    arrayOf(sourceID)
                )
            }

        (normalizedAliases + sourceIDs + targetConversationID).forEach { alias ->
            db.insertWithOnConflict(
                "conversation_aliases",
                null,
                ContentValues().apply {
                    put("alias", alias)
                    put("conversation_id", targetConversationID)
                },
                SQLiteDatabase.CONFLICT_REPLACE
            )
        }
        updateConversationMetadataLocked(
            db,
            targetConversationID,
            effectiveDisplayName,
            now
        )
    }

    private fun markWrittenToLocked(
        db: SQLiteDatabase,
        conversationID: String,
        message: BitchatMessage
    ) {
        if (trust.isOwnMessage(applicationContext, message)) {
            markWrittenToLocked(db, conversationID)
        }
    }

    private fun markWrittenToLocked(db: SQLiteDatabase, conversationID: String) {
        db.execSQL(
            "UPDATE conversations SET written_to = 1 WHERE conversation_id = ? AND written_to = 0",
            arrayOf(conversationID)
        )
    }

    /** People become and stop being contacts elsewhere, so this is looked up when it matters. */
    private fun refreshContactsLocked(db: SQLiteDatabase) {
        val contacts = trust.knownContacts(applicationContext)
        if (contacts.isComplete) {
            db.execSQL("UPDATE conversations SET is_contact = 0 WHERE is_contact = 1")
        }
        contacts.conversationIDs.chunked(400).forEach { ids ->
            val placeholders = ids.joinToString(",") { "?" }
            db.execSQL(
                """
                UPDATE conversations SET is_contact = 1 WHERE conversation_id IN (
                    SELECT conversation_id FROM conversation_aliases
                    WHERE alias IN ($placeholders)
                )
                """.trimIndent(),
                ids.toTypedArray()
            )
        }
    }

    private fun storedConversationDisplayNameLocked(
        db: SQLiteDatabase,
        conversationID: String
    ): String? = db.query(
        "conversations",
        arrayOf("conversation_id", "display_name", "display_name_ciphertext"),
        "conversation_id = ? COLLATE NOCASE",
        arrayOf(conversationID),
        null,
        null,
        null,
        "1"
    ).use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val storedConversationID = cursor.string("conversation_id")
        cursor.blobOrNull("display_name_ciphertext")?.let {
            storageCipher.decrypt(
                it,
                conversationDisplayNameAad(storedConversationID)
            ).toString(Charsets.UTF_8)
        } ?: cursor.nullableString("display_name")
    }

    private fun ensureConversationLocked(
        db: SQLiteDatabase,
        conversationID: String,
        displayName: String?,
        now: Long
    ) {
        db.insertWithOnConflict(
            "conversations",
            null,
            ContentValues().apply {
                put("conversation_id", conversationID)
                putNull("display_name")
                if (!displayName.isNullOrBlank()) {
                    put(
                        "display_name_ciphertext",
                        encryptText(displayName, conversationDisplayNameAad(conversationID))
                    )
                }
                put("created_at", now)
                put("updated_at", now)
            },
            SQLiteDatabase.CONFLICT_IGNORE
        )
    }

    private fun updateConversationMetadataLocked(
        db: SQLiteDatabase,
        conversationID: String,
        displayName: String?,
        now: Long
    ) {
        db.update(
            "conversations",
            ContentValues().apply {
                if (!displayName.isNullOrBlank()) {
                    putNull("display_name")
                    put(
                        "display_name_ciphertext",
                        encryptText(displayName, conversationDisplayNameAad(conversationID))
                    )
                }
                put("updated_at", now)
            },
            "conversation_id = ? COLLATE NOCASE",
            arrayOf(conversationID)
        )
    }

    private fun resolveStoredConversationLocked(db: SQLiteDatabase, value: String): String {
        if (value.isBlank()) return value
        return db.rawQuery(
            "SELECT conversation_id FROM conversation_aliases WHERE alias = ? COLLATE NOCASE",
            arrayOf(value)
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else value
        }
    }

    private fun isDeletedMessageLocked(db: SQLiteDatabase, messageID: String): Boolean =
        db.longForQuery(
            "SELECT COUNT(*) FROM deleted_private_messages WHERE message_id = ?",
            arrayOf(messageID)
        ) > 0L

    private fun pruneDeletedMessageIDsLocked(db: SQLiteDatabase) {
        val excess = (
            db.longForQuery(
                "SELECT COUNT(*) FROM deleted_private_messages",
                emptyArray()
            ) - maxMessagesTotal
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

    private fun pruneConversationLocked(
        db: SQLiteDatabase,
        conversationID: String
    ): Set<String> {
        val count = db.longForQuery(
            "SELECT COUNT(*) FROM private_messages WHERE conversation_id = ? COLLATE NOCASE",
            arrayOf(conversationID)
        )
        val excess = (count - maxMessagesPerConversation).coerceAtLeast(0L)
        if (excess == 0L) return emptySet()
        // Whoever writes a lot while we are away must not push out everything we have read.
        val unread = db.longForQuery(
            "SELECT COUNT(*) FROM private_messages " +
                "WHERE conversation_id = ? COLLATE NOCASE AND is_read = 0",
            arrayOf(conversationID)
        )
        val unreadExcess = (unread - maxUnreadPerConversation(maxMessagesPerConversation))
            .coerceIn(0L, excess)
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
            ORDER BY
                arrival_sequence IN (
                    SELECT arrival_sequence FROM private_messages
                    WHERE conversation_id = ? COLLATE NOCASE AND is_read = 0
                    ORDER BY arrival_sequence ASC
                    LIMIT $unreadExcess
                ) DESC,
                is_read DESC,
                arrival_sequence ASC
            LIMIT $excess
            """.trimIndent(),
            arrayOf(conversationID, conversationID, conversationID)
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }.let { deleteMessagesLocked(db, it) }
    }

    /** Deletes messages for good and returns the files nothing refers to any more. */
    private fun deleteMessagesLocked(db: SQLiteDatabase, messageIDs: List<String>): Set<String> {
        val attachmentCandidates = attachmentCandidatesLocked(db, messageIDs)
        tombstoneMessagesLocked(db, messageIDs)
        messageIDs.forEach { db.delete("private_messages", "message_id = ?", arrayOf(it)) }
        pruneDeletedMessageIDsLocked(db)
        return unreferencedAttachmentPathsLocked(db, attachmentCandidates)
    }

    /**
     * What all messages, the unread ones, and those of strangers take up. A file several messages
     * share counts once, and only as unread or as a stranger's if that is true for all of them.
     */
    private fun storageUsageLocked(db: SQLiteDatabase): StorageUsage {
        val (messages, payload) = db.rawQuery(
            """
            SELECT COUNT(*), SUM(is_unread), SUM(is_stranger),
                SUM(size), SUM(size * is_unread), SUM(size * is_stranger)
            FROM (
                SELECT length(candidate.payload_ciphertext) AS size,
                    ${UNREAD.condition} AS is_unread,
                    ${STRANGERS.condition} AS is_stranger
                FROM private_messages AS candidate
            )
            """.trimIndent(),
            null
        ).use { cursor ->
            cursor.moveToFirst()
            List(3, cursor::getLong) to List(3) { cursor.getLong(3 + it) }
        }
        val media = db.rawQuery(
            """
            SELECT SUM(size), SUM(size * is_unread), SUM(size * is_stranger)
            FROM (
                SELECT MAX(attachment.byte_size) AS size,
                    MIN(${UNREAD.condition}) AS is_unread,
                    MIN(${STRANGERS.condition}) AS is_stranger
                FROM message_attachments AS attachment
                INNER JOIN private_messages AS candidate USING (message_id)
                GROUP BY attachment.path_hash
            )
            """.trimIndent(),
            null
        ).use { cursor ->
            cursor.moveToFirst()
            List(3, cursor::getLong)
        }
        fun amount(index: Int) = StorageAmount(messages[index], payload[index], media[index])
        return StorageUsage(total = amount(0), unread = amount(1), strangers = amount(2))
    }

    private fun registerAttachmentLocked(db: SQLiteDatabase, message: BitchatMessage) {
        if (message.type !in MEDIA_MESSAGE_TYPES) return
        val path = appOwnedCanonicalPath(message.content) ?: return
        val pathBytes = path.toByteArray(Charsets.UTF_8)
        db.insertWithOnConflict(
            "message_attachments",
            null,
            ContentValues().apply {
                put("message_id", message.id)
                put("path_hash", MessageDigest.getInstance("SHA-256").digest(pathBytes))
                put(
                    "path_ciphertext",
                    storageCipher.encrypt(pathBytes, attachmentPathAad(message.id))
                )
                put("byte_size", File(path).takeIf(File::isFile)?.length() ?: 0L)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    private fun queryMessageIDsLocked(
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

    private fun attachmentCandidatesLocked(
        db: SQLiteDatabase,
        messageIDs: Collection<String>
    ): List<AttachmentCandidate> {
        if (messageIDs.isEmpty()) return emptyList()
        return buildList {
            messageIDs.toList().chunked(400).forEach { chunk ->
                val placeholders = chunk.joinToString(",") { "?" }
                db.rawQuery(
                    """
                    SELECT message_id, path_hash, path_ciphertext
                    FROM message_attachments
                    WHERE message_id IN ($placeholders)
                    """.trimIndent(),
                    chunk.toTypedArray()
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val messageID = cursor.getString(0)
                        val path = storageCipher.decrypt(
                            cursor.getBlob(2),
                            attachmentPathAad(messageID)
                        ).toString(Charsets.UTF_8)
                        add(
                            AttachmentCandidate(
                                pathHash = cursor.getBlob(1),
                                canonicalPath = path
                            )
                        )
                    }
                }
            }
        }
    }

    /**
     * The candidates no message uses. A file an undo may still need is left out as well:
     * [pendingMediaDeletions] returns it later. What [ignoredDeletionID] kept does not count.
     */
    internal fun unreferencedAttachmentPathsLocked(
        db: SQLiteDatabase,
        candidates: Collection<AttachmentCandidate>,
        ignoredDeletionID: String? = null
    ): Set<String> = candidates
        .filterNot { candidate ->
            attachmentInUseLocked(db, candidate.pathHash, countPending = true, ignoredDeletionID)
        }
        .mapTo(linkedSetOf(), AttachmentCandidate::canonicalPath)

    private fun attachmentInUseLocked(
        db: SQLiteDatabase,
        pathHash: ByteArray,
        countPending: Boolean,
        ignoredDeletionID: String? = null
    ): Boolean {
        val hash = pathHash.toHex().uppercase()
        val args = mutableListOf(hash, hash)
        val sql = StringBuilder(
            "SELECT (SELECT COUNT(*) FROM message_attachments WHERE hex(path_hash) = ?)" +
                " + (SELECT COUNT(*) FROM nearby_messages WHERE hex(path_hash) = ?)"
        )
        if (countPending) {
            sql.append(" + (SELECT COUNT(*) FROM pending_media_deletions WHERE hex(path_hash) = ?")
            args += hash
            if (ignoredDeletionID != null) {
                sql.append(" AND deletion_id <> ?")
                args += ignoredDeletionID
            }
            sql.append(")")
        }
        return db.rawQuery(sql.toString(), args.toTypedArray()).use { cursor ->
            cursor.moveToFirst()
            cursor.getLong(0) != 0L
        }
    }

    private fun appOwnedRoots(): List<File> =
        listOf(applicationContext.filesDir, applicationContext.cacheDir)
            .mapNotNull { runCatching { it.canonicalFile }.getOrNull() }

    /** The canonical paths of all files of the app. Only for what cannot be found otherwise. */
    internal fun appOwnedFiles(): List<String> =
        appOwnedRoots().flatMap { root -> root.walkTopDown().filter(File::isFile).map(File::getPath) }

    internal fun appOwnedCanonicalPath(value: String): String? {
        val file = runCatching { File(value.trim()).canonicalFile }.getOrNull() ?: return null
        return file.path.takeIf { path ->
            appOwnedRoots().any { root ->
                path == root.path || path.startsWith(root.path + File.separator)
            }
        }
    }

    private fun attachmentPathAad(messageID: String): ByteArray =
        "attachment:$messageID:path".toByteArray(Charsets.UTF_8)

    private fun pendingMediaPathAad(pathHash: ByteArray): ByteArray =
        "pending-media:${pathHash.toHex()}:path".toByteArray(Charsets.UTF_8)

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private enum class PruneReadFilter {
        ANY,
        READ_ONLY
    }

    private data class StorageAmount(
        val messages: Long,
        val payloadBytes: Long,
        val mediaBytes: Long
    ) {
        fun exceedsAny(limits: StorageAmount): Boolean =
            messages > limits.messages ||
                payloadBytes > limits.payloadBytes ||
                mediaBytes > limits.mediaBytes
    }

    private data class StorageUsage(
        val total: StorageAmount,
        val unread: StorageAmount,
        val strangers: StorageAmount
    )

    /**
     * Messages that may only take up part of the storage once it is full. [condition] and [order],
     * which says what goes first, are about a row of `private_messages AS candidate`.
     */
    private class PruneShare(val condition: String, val order: String)

    private val limits = StorageAmount(maxMessagesTotal.toLong(), maxPayloadBytes, maxMediaBytes)

    /** The share of [limit] that unread messages, or those of strangers, may use. */
    private fun shareOf(limit: Long): Long =
        if (limit > 0L) (limit / SHARE_DIVISOR).coerceAtLeast(1L) else 0L

    /**
     * What to delete because [used], the part of [total] that [share] takes up, is over budget for
     * a limit that is exceeded. Empty if it is not.
     */
    private fun pruneShareLocked(
        db: SQLiteDatabase,
        total: StorageAmount,
        used: StorageAmount,
        share: PruneShare
    ): List<String> {
        fun excess(select: (StorageAmount) -> Long): Long = minOf(
            select(total) - select(limits),
            select(used) - shareOf(select(limits))
        )
        val messages = excess(StorageAmount::messages)
        val payloadBytes = excess(StorageAmount::payloadBytes)
        return when {
            messages > 0 -> selectPrunableLocked(db, share.condition, share.order, messages)
            payloadBytes > 0 -> selectPrunableLocked(
                db, share.condition, share.order, payloadBytes = payloadBytes
            )
            // Files differ in size and may be shared, so look again after each one.
            excess(StorageAmount::mediaBytes) > 0 -> selectPrunableLocked(
                db,
                """
                candidate.message_id IN (
                    SELECT message_id FROM message_attachments WHERE path_hash IN (
                        SELECT attachment.path_hash
                        FROM message_attachments AS attachment
                        INNER JOIN private_messages AS candidate USING (message_id)
                        GROUP BY attachment.path_hash
                        HAVING MIN(${share.condition}) = 1 AND MAX(attachment.byte_size) > 0
                    )
                )
                """.trimIndent(),
                share.order,
                messages = 1
            )
            else -> emptyList()
        }
    }

    /** What to delete when everybody is within budget: the oldest, read messages first. */
    private fun pruneOldestLocked(db: SQLiteDatabase, total: StorageAmount): List<String> {
        val messages = total.messages - limits.messages
        val payloadBytes = total.payloadBytes - limits.payloadBytes
        fun oldest(readFilter: PruneReadFilter, preserveLatest: Boolean): List<String> {
            val condition = listOfNotNull(
                "candidate.is_read = 1".takeIf { readFilter == PruneReadFilter.READ_ONLY },
                HAS_NEWER.takeIf { preserveLatest }
            ).joinToString(" AND ").ifEmpty { "1" }
            val order = "candidate.arrival_sequence ASC"
            return when {
                messages > 0 -> selectPrunableLocked(db, condition, order, messages)
                payloadBytes > 0 ->
                    selectPrunableLocked(db, condition, order, payloadBytes = payloadBytes)
                else -> selectPrunableLocked(db, condition, order, messages = 1)
            }
        }
        return oldest(PruneReadFilter.READ_ONLY, preserveLatest = true)
            .ifEmpty { oldest(PruneReadFilter.ANY, preserveLatest = true) }
            // A store with one message in every conversation still needs a hard bound.
            .ifEmpty { oldest(PruneReadFilter.READ_ONLY, preserveLatest = false) }
            .ifEmpty { oldest(PruneReadFilter.ANY, preserveLatest = false) }
    }

    /**
     * The first messages by [order] that match [condition]: as many as [messages] says, or enough
     * to free [payloadBytes].
     */
    private fun selectPrunableLocked(
        db: SQLiteDatabase,
        condition: String,
        order: String,
        messages: Long = Long.MAX_VALUE,
        payloadBytes: Long = Long.MAX_VALUE
    ): List<String> = db.rawQuery(
        """
        SELECT candidate.message_id, length(candidate.payload_ciphertext)
        FROM private_messages AS candidate
        WHERE $condition
        ORDER BY $order
        LIMIT ${minOf(messages, PRUNE_BATCH_SIZE.toLong())}
        """.trimIndent(),
        null
    ).use { cursor ->
        buildList {
            var freed = 0L
            while (freed < payloadBytes && cursor.moveToNext()) {
                add(cursor.getString(0))
                freed += cursor.getLong(1)
            }
        }
    }

    private fun deleteEmptyConversationsLocked(db: SQLiteDatabase) {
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

    private fun tombstoneMessagesLocked(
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

    private fun SQLiteDatabase.queryValues(
        table: String,
        resultColumn: String,
        selectionValues: Set<String>
    ): Set<String> {
        if (selectionValues.isEmpty()) return emptySet()
        val placeholders = selectionValues.joinToString(",") { "?" }
        return rawQuery(
            "SELECT $resultColumn FROM $table WHERE alias IN ($placeholders)",
            selectionValues.toTypedArray()
        ).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }
    }

    private fun SQLiteDatabase.longForQuery(sql: String, args: Array<String>): Long =
        rawQuery(sql, args).use { cursor ->
            cursor.moveToFirst()
            cursor.getLong(0)
        }

    private fun BitchatMessage.toContentValues(
        conversationID: String,
        isRead: Boolean
    ): ContentValues = ContentValues().apply {
        put("message_id", id)
        put("conversation_id", conversationID)
        // Version 1 columns remain for lossless migration compatibility, but sensitive values are
        // scrubbed and only the authenticated encrypted payload is populated for new writes.
        put("sender", "")
        put("content", "")
        put("message_type", type.ordinal)
        put("sent_at", timestamp.time)
        put("received_at", System.currentTimeMillis())
        put("is_relay", isRelay.asInt())
        putNull("original_sender")
        put("is_private", isPrivate.asInt())
        putNull("recipient_nickname")
        putNull("sender_peer_id")
        putNull("mentions_json")
        putNull("channel_name")
        putNull("encrypted_content")
        put("is_encrypted", isEncrypted.asInt())
        putAll(deliveryValues(deliveryStatus, includeSensitiveText = false))
        putNull("sender_nostr_pubkey")
        put("payload_ciphertext", encryptMessagePayload(this@toContentValues))
        put("is_read", isRead.asInt())
    }

    private fun deliveryValues(
        status: DeliveryStatus?,
        includeSensitiveText: Boolean = true
    ): ContentValues = ContentValues().apply {
        when (status) {
            null -> put("delivery_type", 0)
            DeliveryStatus.Sending -> put("delivery_type", 1)
            DeliveryStatus.Sent -> put("delivery_type", 2)
            is DeliveryStatus.Delivered -> {
                put("delivery_type", 3)
                if (includeSensitiveText) put("delivery_text", status.to) else putNull("delivery_text")
                put("delivery_at", status.at.time)
            }
            is DeliveryStatus.Read -> {
                put("delivery_type", 4)
                if (includeSensitiveText) put("delivery_text", status.by) else putNull("delivery_text")
                put("delivery_at", status.at.time)
            }
            is DeliveryStatus.Failed -> {
                put("delivery_type", 5)
                if (includeSensitiveText) put("delivery_text", status.reason) else putNull("delivery_text")
            }
            is DeliveryStatus.PartiallyDelivered -> {
                put("delivery_type", PARTIALLY_DELIVERED_TYPE)
                put("delivery_reached", status.reached)
                put("delivery_total", status.total)
            }
        }
    }

    private fun Cursor.toMessage(): BitchatMessage {
        val messageID = string("message_id")
        val encryptedPayload = blobOrNull("payload_ciphertext")
            ?: error("Conversation message $messageID has no encrypted payload")
        val payload = decryptMessagePayload(messageID, encryptedPayload)
        return BitchatMessage(
            id = messageID,
            sender = payload.sender,
            content = payload.content,
            type = BitchatMessageType.entries.getOrElse(int("message_type")) {
                BitchatMessageType.Message
            },
            timestamp = Date(long("sent_at")),
            isRelay = boolean("is_relay"),
            originalSender = payload.originalSender,
            isPrivate = boolean("is_private"),
            recipientNickname = payload.recipientNickname,
            senderPeerID = payload.senderPeerID,
            mentions = payload.mentions,
            channel = payload.channel,
            encryptedContent = payload.encryptedContent,
            isEncrypted = boolean("is_encrypted"),
            deliveryStatus = toDeliveryStatus(payload.deliveryText),
            senderNostrPubkey = payload.senderNostrPubkey,
            wireMessageID = payload.wireMessageID
        ).withStoredAuthor(payload.author)
    }

    private fun Cursor.toLegacyMessage(): BitchatMessage = BitchatMessage(
        id = string("message_id"),
        sender = string("sender"),
        content = string("content"),
        type = BitchatMessageType.entries.getOrElse(int("message_type")) {
            BitchatMessageType.Message
        },
        timestamp = Date(long("sent_at")),
        isRelay = boolean("is_relay"),
        originalSender = nullableString("original_sender"),
        isPrivate = boolean("is_private"),
        recipientNickname = nullableString("recipient_nickname"),
        senderPeerID = nullableString("sender_peer_id"),
        mentions = nullableString("mentions_json")?.let(::jsonStringList),
        channel = nullableString("channel_name"),
        encryptedContent = blobOrNull("encrypted_content"),
        isEncrypted = boolean("is_encrypted"),
        deliveryStatus = toDeliveryStatus(),
        senderNostrPubkey = nullableString("sender_nostr_pubkey")
    ).withStoredAuthor(null)

    /**
     * Rows of older versions have no author. Those versions named their notices "system" and left
     * out who the notice was for, while a message somebody sent always names its recipient.
     */
    private fun BitchatMessage.withStoredAuthor(stored: String?): BitchatMessage = when {
        stored != null -> copy(
            author = MessageAuthor.entries.firstOrNull { it.name == stored } ?: MessageAuthor.Other
        )
        sender == "system" && recipientNickname == null && senderNostrPubkey == null &&
            deliveryStatus == null && type == BitchatMessageType.Message ->
            copy(author = MessageAuthor.App)
        else -> this
    }

    private fun Cursor.toDeliveryStatus(deliveryText: String? = nullableString("delivery_text")):
        DeliveryStatus? = when (int("delivery_type")) {
        1 -> DeliveryStatus.Sending
        2 -> DeliveryStatus.Sent
        3 -> DeliveryStatus.Delivered(
            to = deliveryText.orEmpty(),
            at = Date(nullableLong("delivery_at") ?: 0L)
        )
        4 -> DeliveryStatus.Read(
            by = deliveryText.orEmpty(),
            at = Date(nullableLong("delivery_at") ?: 0L)
        )
        5 -> DeliveryStatus.Failed(deliveryText.orEmpty())
        PARTIALLY_DELIVERED_TYPE -> DeliveryStatus.PartiallyDelivered(
            reached = nullableInt("delivery_reached") ?: 0,
            total = nullableInt("delivery_total") ?: 0
        )
        else -> null
    }

    private fun jsonStringList(json: String): List<String> {
        val array = JSONArray(json)
        return buildList(array.length()) {
            for (index in 0 until array.length()) add(array.getString(index))
        }
    }

    private fun Cursor.index(column: String): Int = getColumnIndexOrThrow(column)
    private fun Cursor.string(column: String): String = getString(index(column))
    private fun Cursor.nullableString(column: String): String? =
        index(column).let { if (isNull(it)) null else getString(it) }
    private fun Cursor.int(column: String): Int = getInt(index(column))
    private fun Cursor.nullableInt(column: String): Int? =
        index(column).let { if (isNull(it)) null else getInt(it) }
    private fun Cursor.long(column: String): Long = getLong(index(column))
    private fun Cursor.nullableLong(column: String): Long? =
        index(column).let { if (isNull(it)) null else getLong(it) }
    private fun Cursor.boolean(column: String): Boolean = int(column) != 0
    private fun Cursor.blobOrNull(column: String): ByteArray? =
        index(column).let { if (isNull(it)) null else getBlob(it) }
    private fun Boolean.asInt(): Int = if (this) 1 else 0

    private fun encryptMessagePayload(message: BitchatMessage): ByteArray {
        val json = JSONObject().apply {
            put("sender", message.sender)
            put("content", message.content)
            putNullable("original_sender", message.originalSender)
            putNullable("recipient_nickname", message.recipientNickname)
            putNullable("sender_peer_id", message.senderPeerID)
            putNullable("mentions_json", message.mentions?.let(::JSONArray))
            putNullable("channel_name", message.channel)
            putNullable(
                "encrypted_content",
                message.encryptedContent?.let {
                    Base64.encodeToString(it, Base64.NO_WRAP)
                }
            )
            putNullable("delivery_text", message.deliveryStatus.sensitiveText())
            putNullable("sender_nostr_pubkey", message.senderNostrPubkey)
            putNullable("wire_message_id", message.wireMessageID)
            put("author", message.author.name)
        }
        return storageCipher.encrypt(
            json.toString().toByteArray(Charsets.UTF_8),
            messagePayloadAad(message.id)
        )
    }

    private fun decryptMessagePayload(
        messageID: String,
        encryptedPayload: ByteArray
    ): StoredMessagePayload {
        val json = JSONObject(
            storageCipher.decrypt(encryptedPayload, messagePayloadAad(messageID))
                .toString(Charsets.UTF_8)
        )
        return StoredMessagePayload(
            sender = json.getString("sender"),
            content = json.getString("content"),
            originalSender = json.optionalString("original_sender"),
            recipientNickname = json.optionalString("recipient_nickname"),
            senderPeerID = json.optionalString("sender_peer_id"),
            mentions = json.optionalArray("mentions_json")?.let(::jsonStringList),
            channel = json.optionalString("channel_name"),
            encryptedContent = json.optionalString("encrypted_content")?.let {
                Base64.decode(it, Base64.NO_WRAP)
            },
            deliveryText = json.optionalString("delivery_text"),
            senderNostrPubkey = json.optionalString("sender_nostr_pubkey"),
            wireMessageID = json.optionalString("wire_message_id"),
            author = json.optionalString("author")
        )
    }

    private fun encryptText(value: String, associatedData: ByteArray): ByteArray =
        storageCipher.encrypt(value.toByteArray(Charsets.UTF_8), associatedData)

    private fun messagePayloadAad(messageID: String): ByteArray =
        "message:$messageID".toByteArray(Charsets.UTF_8)

    private fun conversationDisplayNameAad(conversationID: String): ByteArray =
        "conversation:$conversationID:display-name".toByteArray(Charsets.UTF_8)

    private fun scrubLegacyPayloadColumns(values: ContentValues) {
        values.put("sender", "")
        values.put("content", "")
        values.putNull("original_sender")
        values.putNull("recipient_nickname")
        values.putNull("sender_peer_id")
        values.putNull("mentions_json")
        values.putNull("channel_name")
        values.putNull("encrypted_content")
        values.putNull("delivery_text")
        values.putNull("sender_nostr_pubkey")
    }

    private fun JSONObject.putNullable(key: String, value: Any?) {
        put(key, value ?: JSONObject.NULL)
    }

    private fun JSONObject.optionalString(key: String): String? =
        if (!has(key) || isNull(key)) null else getString(key)

    private fun JSONObject.optionalArray(key: String): JSONArray? =
        if (!has(key) || isNull(key)) null else getJSONArray(key)

    private fun jsonStringList(array: JSONArray): List<String> =
        buildList(array.length()) {
            for (index in 0 until array.length()) add(array.getString(index))
        }

    private fun DeliveryStatus?.sensitiveText(): String? = when (this) {
        is DeliveryStatus.Delivered -> to
        is DeliveryStatus.Read -> by
        is DeliveryStatus.Failed -> reason
        else -> null
    }

    private data class StoredMessagePayload(
        val sender: String,
        val content: String,
        val originalSender: String?,
        val recipientNickname: String?,
        val senderPeerID: String?,
        val mentions: List<String>?,
        val channel: String?,
        val encryptedContent: ByteArray?,
        val deliveryText: String?,
        val senderNostrPubkey: String?,
        val wireMessageID: String?,
        val author: String?
    )

    private val MESSAGE_COLUMNS = arrayOf(
        "arrival_sequence",
        "message_id",
        "conversation_id",
        "sender",
        "content",
        "message_type",
        "sent_at",
        "received_at",
        "is_relay",
        "original_sender",
        "is_private",
        "recipient_nickname",
        "sender_peer_id",
        "mentions_json",
        "channel_name",
        "encrypted_content",
        "is_encrypted",
        "delivery_type",
        "delivery_text",
        "delivery_at",
        "delivery_reached",
        "delivery_total",
        "sender_nostr_pubkey",
        "payload_ciphertext",
        "is_read"
    )

    private val LEGACY_MESSAGE_COLUMNS = MESSAGE_COLUMNS.filterNot {
        it == "payload_ciphertext" || it == "received_at"
    }.toTypedArray()
}
