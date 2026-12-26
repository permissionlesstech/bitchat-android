package com.bitchat.android.conversations

import android.content.Context
import android.util.Log
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-wide, serialized persistence for private conversations and the public mesh chat ([nearby]).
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
    now: () -> Long = System::currentTimeMillis
) {
    companion object {
        private const val TAG = "ConversationRepository"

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

    val nearby = NearbyStore(
        scope = scope,
        unfinishedRemoval = File(applicationContext.noBackupFilesDir, "$databaseName.nearby-removal"),
        now = now,
        history = database.nearby,
        deleteStoredMedia = ::deleteStoredMedia
    )
    private val _storeState =
        MutableStateFlow<ConversationStoreState>(ConversationStoreState.Loading)
    val storeState: StateFlow<ConversationStoreState> = _storeState.asStateFlow()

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

    fun upsertMessage(
        conversationID: String,
        aliases: Set<String>,
        displayName: String?,
        message: BitchatMessage,
        isRead: Boolean
    ) {
        scope.launch {
            upsertMessageLocked(conversationID, aliases, displayName, message, isRead)
        }
    }

    suspend fun upsertMessageAndWait(
        conversationID: String,
        aliases: Set<String>,
        displayName: String?,
        message: BitchatMessage,
        isRead: Boolean
    ): Boolean = withContext(dispatcher) {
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
                result.replaced
            } catch (error: Exception) {
                Log.e(TAG, "Unable to persist message content: ${error.message}")
                false
            }
        }

    fun markRead(messageID: String) {
        scope.launch {
            try {
                database.markRead(messageID)
            } catch (error: Exception) {
                Log.e(TAG, "Unable to persist local read state: ${error.message}")
            }
        }
    }

    internal suspend fun setConversationReadAndWait(
        conversationID: String,
        isRead: Boolean
    ): ConversationReadResult = withContext(dispatcher) {
        try {
            ConversationReadResult(
                success = true,
                affectedMessageID = database.setConversationRead(conversationID, isRead)
            )
        } catch (error: Exception) {
            Log.e(TAG, "Unable to update conversation read state", error)
            _storeState.value = ConversationStoreState.Error(
                error.message ?: "Unable to update conversation"
            )
            ConversationReadResult(success = false)
        }
    }

    fun mergeAliases(targetConversationID: String, aliases: Set<String>) {
        scope.launch {
            try {
                database.mergeAliases(targetConversationID, aliases)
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
     * same [deletionID].
     */
    suspend fun deleteConversationKeepingMediaAndWait(
        conversationID: String,
        aliases: Set<String>,
        deletionID: String
    ): Boolean = withContext(dispatcher) {
        deleteConversationLocked(conversationID, aliases, pendingDeletionID = deletionID)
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
        readMessageIDs: Set<String>
    ): Boolean = withContext(dispatcher) {
        try {
            deleteStoredMedia(
                database.restoreConversation(
                    conversationID,
                    aliases,
                    displayName,
                    messages,
                    readMessageIDs
                )
            )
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
            nearby.onWiped()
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

    private fun deleteStoredMedia(paths: Collection<String>) {
        if (paths.isEmpty()) return
        com.bitchat.android.features.file.FileUtils.deleteStoredMediaPaths(
            applicationContext,
            paths
        )
    }

    fun closeForTest() {
        nearby.stopRetention()
        database.close()
    }
}
