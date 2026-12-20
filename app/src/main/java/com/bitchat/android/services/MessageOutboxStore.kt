package com.bitchat.android.services

import android.content.Context
import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import javax.crypto.AEADBadTagException

/**
 * Persisted private-message outbox entry stored in [MessageOutboxStore].
 */
data class PersistedOutboxEntry(
    val conversationID: String,
    val content: String,
    val nickname: String,
    val messageID: String,
    val enqueuedAtMs: Long,
    val sendAttempts: Int = 0,
    val lastAttemptAtMs: Long = 0L,
    val lastSentViaNostr: Boolean = false
)

/**
 * Keystore-sealed persistent store for pending/unacknowledged private messages.
 *
 * Follows the fail-closed vault pattern used by `GroupVault`:
 * - Stored under [Context.getNoBackupFilesDir] so backups and device transfers exclude it.
 * - Encrypted with a dedicated Android Keystore AES-256-GCM key and domain-separated AAD.
 * - Distinguishes [LoadResult.Data], [LoadResult.Empty] (absent or permanently unreadable),
 *   and [LoadResult.Unavailable] (transient I/O or locked Keystore).
 * - If an initial [load] returns [LoadResult.Unavailable], the store enters a deferred state
 *   and refuses to overwrite the durable file on [save] until a later read succeeds and merges
 *   durable entries with in-memory entries while applying peer-scoped acknowledgment tombstones.
 */
class MessageOutboxStore internal constructor(
    private val file: File,
    private val cipher: ConversationStorageCipher
) {
    constructor(context: Context) : this(
        file = defaultFile(context),
        cipher = AndroidConversationStorageCipher(KEY_ALIAS)
    )

    sealed interface LoadResult {
        data class Data(val entries: List<PersistedOutboxEntry>) : LoadResult

        /** Nothing was saved, or the file can never be opened again (bad tag or corrupt payload). */
        data object Empty : LoadResult

        /** Transient I/O or Keystore error; the durable file may still be intact. */
        data object Unavailable : LoadResult
    }

    data class SaveResult(
        val saved: Boolean,
        val mergedEntries: List<PersistedOutboxEntry>? = null
    )

    private val lock = Any()
    private val aad = AAD_LABEL.toByteArray(Charsets.UTF_8)

    @Volatile
    private var deferredLoad: Boolean = false

    // messageID -> set of lowercased peer/conversation scope IDs acknowledged while load was deferred
    private val deferredTombstones = LinkedHashMap<String, MutableSet<String>>()

    // Lowercased peer/conversation scope IDs whose entire outbox was cancelled while load was deferred
    private val deferredCancelledScopes = LinkedHashSet<String>()

    val isLoadDeferred: Boolean
        get() = deferredLoad

    /**
     * Loads persisted outbox entries. On [LoadResult.Unavailable], enters deferred-load mode so
     * subsequent saves cannot clobber the unread durable file.
     */
    fun load(): LoadResult = synchronized(lock) {
        when (val raw = readFromDiskLocked()) {
            is LoadResult.Data -> {
                val filtered = applyTombstonesLocked(raw.entries)
                deferredLoad = false
                deferredTombstones.clear()
                deferredCancelledScopes.clear()
                LoadResult.Data(filtered)
            }
            LoadResult.Empty -> {
                deferredLoad = false
                deferredTombstones.clear()
                deferredCancelledScopes.clear()
                LoadResult.Empty
            }
            LoadResult.Unavailable -> {
                deferredLoad = true
                LoadResult.Unavailable
            }
        }
    }

    /**
     * Records a peer-scoped acknowledgment tombstone while disk load is deferred, so a message
     * acknowledged before Keystore unlocks is excluded when the durable file is later merged.
     */
    fun recordAcknowledgment(messageID: String, peerScopeIDs: Set<String>) {
        if (messageID.isEmpty()) return
        val normalizedScopes = peerScopeIDs
            .asSequence()
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
        if (normalizedScopes.isEmpty()) return
        synchronized(lock) {
            if (!deferredLoad) return
            deferredTombstones.getOrPut(messageID) { linkedSetOf() }.addAll(normalizedScopes)
        }
    }

    /**
     * Records a peer-scoped cancellation tombstone while disk load is deferred, so durable entries
     * for those conversation/alias scopes are excluded when the durable file is later merged
     * (while newer in-memory entries enqueued after the cancellation remain preserved).
     */
    fun recordPeerCancellation(peerScopeIDs: Set<String>) {
        val normalizedScopes = peerScopeIDs
            .asSequence()
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
        if (normalizedScopes.isEmpty()) return
        synchronized(lock) {
            if (!deferredLoad) return
            deferredCancelledScopes.addAll(normalizedScopes)
        }
    }

    /**
     * Saves [entries] atomically. If disk load is currently deferred, attempts to read and merge
     * durable entries first; returns false without modifying disk if the durable file is still
     * unavailable.
     */
    fun save(entries: List<PersistedOutboxEntry>): Boolean =
        saveAndReconcile(entries).saved

    /**
     * Saves [entries] atomically and returns the merged entry list when reconciling out of
     * deferred-load mode so callers can also adopt recovered durable entries in memory.
     */
    fun saveAndReconcile(entries: List<PersistedOutboxEntry>): SaveResult = synchronized(lock) {
        if (deferredLoad) {
            when (val raw = readFromDiskLocked()) {
                LoadResult.Unavailable -> return SaveResult(saved = false, mergedEntries = null)
                LoadResult.Empty -> {
                    if (!writeEntriesLocked(entries)) {
                        return SaveResult(saved = false, mergedEntries = null)
                    }
                    deferredLoad = false
                    deferredTombstones.clear()
                    deferredCancelledScopes.clear()
                    return SaveResult(saved = true, mergedEntries = entries)
                }
                is LoadResult.Data -> {
                    val filteredDurable = applyTombstonesLocked(raw.entries)
                    val merged = mergeEntries(filteredDurable, entries)
                    if (!writeEntriesLocked(merged)) {
                        return SaveResult(saved = false, mergedEntries = null)
                    }
                    deferredLoad = false
                    deferredTombstones.clear()
                    deferredCancelledScopes.clear()
                    return SaveResult(saved = true, mergedEntries = merged)
                }
            }
        }
        val written = writeEntriesLocked(entries)
        SaveResult(saved = written, mergedEntries = if (written) entries else null)
    }

    /**
     * Destroys the Keystore key and deletes both the sealed file and any temporary staging file,
     * even if [load] never succeeded. Returns true only when both key destruction and file deletion
     * succeed.
     */
    fun wipe(): Boolean = synchronized(lock) {
        deferredLoad = false
        deferredTombstones.clear()
        deferredCancelledScopes.clear()
        val keyDestroyed = runCatching { cipher.destroyKey() }.isSuccess
        val filesDeleted = listOf(file, tempFile()).all { !it.exists() || it.delete() }
        keyDestroyed && filesDeleted
    }

    private fun tempFile(): File = File(file.path + ".tmp")

    private fun readFromDiskLocked(): LoadResult {
        val sealed = try {
            if (!file.exists()) return LoadResult.Empty
            file.readBytes()
        } catch (_: IOException) {
            return LoadResult.Unavailable
        } catch (_: SecurityException) {
            return LoadResult.Unavailable
        }
        if (sealed.isEmpty()) return LoadResult.Empty

        val plaintext = try {
            cipher.decrypt(sealed, aad)
        } catch (_: AEADBadTagException) {
            return LoadResult.Empty
        } catch (_: IllegalArgumentException) {
            return LoadResult.Empty
        } catch (_: Exception) {
            return LoadResult.Unavailable
        }

        return decodePayload(plaintext) ?: LoadResult.Empty
    }

    private fun writeEntriesLocked(entries: List<PersistedOutboxEntry>): Boolean {
        val plaintext = encodePayload(entries)
        val sealed = try {
            cipher.encrypt(plaintext, aad)
        } catch (_: GeneralSecurityException) {
            return false
        } catch (_: RuntimeException) {
            return false
        }

        val temporary = tempFile()
        return try {
            file.parentFile?.mkdirs()
            FileOutputStream(temporary).use { output ->
                output.write(sealed)
                output.fd.sync()
            }
            moveAtomicallyWithFallback(temporary, file)
            true
        } catch (e: IOException) {
            Log.w(TAG, "Failed to persist outbox atomically: ${e.message}")
            temporary.delete()
            false
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unexpected error persisting outbox: ${e.message}")
            temporary.delete()
            false
        }
    }

    private fun moveAtomicallyWithFallback(source: File, destination: File) {
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: IOException) {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    private fun applyTombstonesLocked(durable: List<PersistedOutboxEntry>): List<PersistedOutboxEntry> {
        if (deferredTombstones.isEmpty() && deferredCancelledScopes.isEmpty()) return durable
        return durable.filterNot { entry ->
            val normalizedConversationID = entry.conversationID.trim().lowercase()
            if (normalizedConversationID in deferredCancelledScopes) return@filterNot true
            val scopes = deferredTombstones[entry.messageID] ?: return@filterNot false
            normalizedConversationID in scopes
        }
    }

    private fun mergeEntries(
        durable: List<PersistedOutboxEntry>,
        inMemory: List<PersistedOutboxEntry>
    ): List<PersistedOutboxEntry> {
        // Deduplicate by (conversationID, messageID) so peer-scoped colliding IDs remain isolated
        // while newer in-memory state supersedes matching durable entries.
        val merged = LinkedHashMap<Pair<String, String>, PersistedOutboxEntry>(durable.size + inMemory.size)
        for (entry in durable) {
            merged[entry.conversationID.trim().lowercase() to entry.messageID] = entry
        }
        for (entry in inMemory) {
            merged[entry.conversationID.trim().lowercase() to entry.messageID] = entry
        }
        return merged.values.toList()
    }

    private fun encodePayload(entries: List<PersistedOutboxEntry>): ByteArray {
        val root = JsonObject()
        root.addProperty(FIELD_VERSION, FORMAT_VERSION)
        val array = JsonArray()
        for (entry in entries) {
            val item = JsonObject()
            item.addProperty(FIELD_CONVERSATION_ID, entry.conversationID)
            item.addProperty(FIELD_CONTENT, entry.content)
            item.addProperty(FIELD_NICKNAME, entry.nickname)
            item.addProperty(FIELD_MESSAGE_ID, entry.messageID)
            item.addProperty(FIELD_ENQUEUED_AT_MS, entry.enqueuedAtMs)
            item.addProperty(FIELD_SEND_ATTEMPTS, entry.sendAttempts)
            item.addProperty(FIELD_LAST_ATTEMPT_AT_MS, entry.lastAttemptAtMs)
            if (entry.lastSentViaNostr) {
                item.addProperty(FIELD_LAST_SENT_VIA_NOSTR, true)
            }
            array.add(item)
        }
        root.add(FIELD_ENTRIES, array)
        return root.toString().toByteArray(Charsets.UTF_8)
    }

    private fun decodePayload(plaintext: ByteArray): LoadResult.Data? {
        return try {
            val element = JsonParser.parseString(String(plaintext, Charsets.UTF_8))
            if (!element.isJsonObject) return null
            val root = element.asJsonObject
            val version = root.get(FIELD_VERSION)?.takeIf { it.isJsonPrimitive }?.asInt ?: return null
            if (version != FORMAT_VERSION) return null
            val array = root.get(FIELD_ENTRIES)?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
            val entries = ArrayList<PersistedOutboxEntry>(array.size())
            for (itemElement in array) {
                if (!itemElement.isJsonObject) return null
                val item = itemElement.asJsonObject
                val conversationID = item.get(FIELD_CONVERSATION_ID)
                    ?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotEmpty() } ?: return null
                val content = item.get(FIELD_CONTENT)
                    ?.takeIf { it.isJsonPrimitive }?.asString ?: return null
                val nickname = item.get(FIELD_NICKNAME)
                    ?.takeIf { it.isJsonPrimitive }?.asString ?: return null
                val messageID = item.get(FIELD_MESSAGE_ID)
                    ?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotEmpty() } ?: return null
                val enqueuedAtMs = item.get(FIELD_ENQUEUED_AT_MS)
                    ?.takeIf { it.isJsonPrimitive }?.asLong ?: return null
                val sendAttempts = item.get(FIELD_SEND_ATTEMPTS)
                    ?.takeIf { it.isJsonPrimitive }?.asInt?.takeIf { it >= 0 } ?: 0
                val lastAttemptAtMs = item.get(FIELD_LAST_ATTEMPT_AT_MS)
                    ?.takeIf { it.isJsonPrimitive }?.asLong?.takeIf { it >= 0L } ?: 0L
                val lastSentViaNostr = item.get(FIELD_LAST_SENT_VIA_NOSTR)
                    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
                    ?.asBoolean ?: false
                entries.add(
                    PersistedOutboxEntry(
                        conversationID = conversationID,
                        content = content,
                        nickname = nickname,
                        messageID = messageID,
                        enqueuedAtMs = enqueuedAtMs,
                        sendAttempts = sendAttempts,
                        lastAttemptAtMs = lastAttemptAtMs,
                        lastSentViaNostr = lastSentViaNostr
                    )
                )
            }
            LoadResult.Data(entries)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val TAG = "MessageOutboxStore"
        internal const val KEY_ALIAS = "bitchat_message_outbox_v1"
        internal const val AAD_LABEL = "bitchat-message-outbox-v1"
        internal const val DIRECTORY_NAME = "message_outbox"
        internal const val FILE_NAME = "outbox.sealed"

        private const val FORMAT_VERSION = 1
        private const val FIELD_VERSION = "version"
        private const val FIELD_ENTRIES = "entries"
        private const val FIELD_CONVERSATION_ID = "conversationID"
        private const val FIELD_CONTENT = "content"
        private const val FIELD_NICKNAME = "nickname"
        private const val FIELD_MESSAGE_ID = "messageID"
        private const val FIELD_ENQUEUED_AT_MS = "enqueuedAtMs"
        private const val FIELD_SEND_ATTEMPTS = "sendAttempts"
        private const val FIELD_LAST_ATTEMPT_AT_MS = "lastAttemptAtMs"
        private const val FIELD_LAST_SENT_VIA_NOSTR = "lastSentViaNostr"

        fun defaultFile(context: Context): File =
            File(File(context.noBackupFilesDir, DIRECTORY_NAME), FILE_NAME)
    }
}
