package com.bitchat.android.services.routing

import android.content.Context
import android.util.Log
import com.bitchat.android.conversations.AndroidConversationStorageCipher
import com.bitchat.android.conversations.ConversationStorageCipher
import com.bitchat.android.identity.ContactIdentityResolver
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
        val recoveredDurableEntries: List<PersistedOutboxEntry> = emptyList()
    )

    private data class TombstoneSnapshot(
        val epoch: Long,
        val ackedMessages: Map<String, Set<String>>,
        val cancelledScopes: Set<String>
    )

    // Strict lock ordering: ioLock -> tombstoneLock.
    // recordAcknowledgment() and recordPeerCancellation() acquire ONLY tombstoneLock so they
    // never block the caller/main thread on Keystore operations or fd.sync().
    private val ioLock = Any()
    private val tombstoneLock = Any()
    private val aad = AAD_LABEL.toByteArray(Charsets.UTF_8)

    @Volatile
    private var deferredLoad: Boolean = false

    private var tombstoneEpoch: Long = 0L

    // messageID -> (lowercased scope ID -> epoch recorded while load was deferred)
    private val deferredAckedMessages = LinkedHashMap<String, LinkedHashMap<String, Long>>()

    // lowercased scope ID -> epoch recorded while load was deferred
    private val deferredCancelledScopes = LinkedHashMap<String, Long>()

    val isLoadDeferred: Boolean
        get() = deferredLoad

    /**
     * Loads persisted outbox entries. On [LoadResult.Unavailable], enters deferred-load mode so
     * subsequent saves cannot clobber the unread durable file.
     */
    fun load(): LoadResult = synchronized(ioLock) {
        val raw = readFromDiskLocked()
        synchronized(tombstoneLock) {
            when (raw) {
                is LoadResult.Data -> {
                    val snapshot = snapshotTombstonesLocked()
                    val filtered = applyTombstones(raw.entries, snapshot.ackedMessages, snapshot.cancelledScopes)
                    deferredLoad = false
                    deferredAckedMessages.clear()
                    deferredCancelledScopes.clear()
                    LoadResult.Data(filtered)
                }
                LoadResult.Empty -> {
                    deferredLoad = false
                    deferredAckedMessages.clear()
                    deferredCancelledScopes.clear()
                    LoadResult.Empty
                }
                LoadResult.Unavailable -> {
                    deferredLoad = true
                    LoadResult.Unavailable
                }
            }
        }
    }

    /**
     * Records a peer-scoped acknowledgment tombstone while disk load is deferred, so a message
     * acknowledged before Keystore unlocks is excluded when the durable file is later merged.
     *
     * Never blocks on [ioLock] (Keystore decrypt or disk I/O).
     */
    fun recordAcknowledgment(messageID: String, peerScopeIDs: Set<String>) {
        if (messageID.isEmpty()) return
        val normalizedScopes = peerScopeIDs
            .asSequence()
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
        if (normalizedScopes.isEmpty()) return
        synchronized(tombstoneLock) {
            if (!deferredLoad) return
            val epoch = ++tombstoneEpoch
            val scopes = deferredAckedMessages.getOrPut(messageID) { linkedMapOf() }
            for (scope in normalizedScopes) {
                scopes[scope] = epoch
            }
        }
    }

    /**
     * Records a peer-scoped cancellation tombstone while disk load is deferred, so durable entries
     * for those conversation/alias scopes are excluded when the durable file is later merged
     * (while newer in-memory entries enqueued after the cancellation remain preserved).
     *
     * Never blocks on [ioLock] (Keystore decrypt or disk I/O).
     */
    fun recordPeerCancellation(peerScopeIDs: Set<String>) {
        val normalizedScopes = peerScopeIDs
            .asSequence()
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
        if (normalizedScopes.isEmpty()) return
        synchronized(tombstoneLock) {
            if (!deferredLoad) return
            val epoch = ++tombstoneEpoch
            for (scope in normalizedScopes) {
                deferredCancelledScopes[scope] = epoch
            }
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
     * Saves [entries] atomically and returns ONLY the durable entries recovered from disk when
     * reconciling out of deferred-load mode (excluding the caller's pre-I/O [entries] snapshot) so
     * callers can adopt recovered durable entries without resurrecting concurrently flushed or
     * evicted in-memory entries.
     */
    fun saveAndReconcile(entries: List<PersistedOutboxEntry>): SaveResult = synchronized(ioLock) {
        val isDeferred = synchronized(tombstoneLock) { deferredLoad }
        if (isDeferred) {
            when (val raw = readFromDiskLocked()) {
                LoadResult.Unavailable -> return SaveResult(saved = false)
                LoadResult.Empty -> {
                    if (!writeEntriesLocked(entries)) {
                        return SaveResult(saved = false)
                    }
                    synchronized(tombstoneLock) {
                        deferredLoad = false
                        deferredAckedMessages.clear()
                        deferredCancelledScopes.clear()
                    }
                    return SaveResult(saved = true, recoveredDurableEntries = emptyList())
                }
                is LoadResult.Data -> {
                    var currentDurable = raw.entries
                    while (true) {
                        val snapshot = synchronized(tombstoneLock) { snapshotTombstonesLocked() }
                        val filteredDurable = applyTombstones(
                            currentDurable,
                            snapshot.ackedMessages,
                            snapshot.cancelledScopes
                        )
                        val merged = mergeEntries(filteredDurable, entries)
                        if (!writeEntriesLocked(merged)) {
                            return SaveResult(saved = false)
                        }
                        val done = synchronized(tombstoneLock) {
                            clearAppliedSnapshotLocked(snapshot.epoch)
                            if (deferredAckedMessages.isEmpty() && deferredCancelledScopes.isEmpty()) {
                                deferredLoad = false
                                true
                            } else {
                                val remaining = snapshotTombstonesLocked()
                                val reFiltered = applyTombstones(
                                    filteredDurable,
                                    remaining.ackedMessages,
                                    remaining.cancelledScopes
                                )
                                if (reFiltered.size == filteredDurable.size) {
                                    deferredLoad = false
                                    deferredAckedMessages.clear()
                                    deferredCancelledScopes.clear()
                                    true
                                } else {
                                    false
                                }
                            }
                        }
                        if (done) {
                            return SaveResult(saved = true, recoveredDurableEntries = filteredDurable)
                        }
                        currentDurable = filteredDurable
                    }
                }
            }
        }
        val written = writeEntriesLocked(entries)
        SaveResult(saved = written, recoveredDurableEntries = emptyList())
    }

    /**
     * Destroys the Keystore key and deletes both the sealed file and any temporary staging file,
     * even if [load] never succeeded. Returns true only when both key destruction and file deletion
     * succeed.
     */
    fun wipe(): Boolean = synchronized(ioLock) {
        synchronized(tombstoneLock) {
            deferredLoad = false
            tombstoneEpoch++
            deferredAckedMessages.clear()
            deferredCancelledScopes.clear()
        }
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

    private fun snapshotTombstonesLocked(): TombstoneSnapshot {
        val ackedCopy = LinkedHashMap<String, Set<String>>(deferredAckedMessages.size)
        for ((messageID, scopeEpochs) in deferredAckedMessages) {
            ackedCopy[messageID] = LinkedHashSet(scopeEpochs.keys)
        }
        return TombstoneSnapshot(
            epoch = tombstoneEpoch,
            ackedMessages = ackedCopy,
            cancelledScopes = LinkedHashSet(deferredCancelledScopes.keys)
        )
    }

    private fun clearAppliedSnapshotLocked(appliedEpoch: Long) {
        val cancelIter = deferredCancelledScopes.entries.iterator()
        while (cancelIter.hasNext()) {
            if (cancelIter.next().value <= appliedEpoch) {
                cancelIter.remove()
            }
        }
        val ackIter = deferredAckedMessages.entries.iterator()
        while (ackIter.hasNext()) {
            val scopeEpochs = ackIter.next().value
            val scopeIter = scopeEpochs.entries.iterator()
            while (scopeIter.hasNext()) {
                if (scopeIter.next().value <= appliedEpoch) {
                    scopeIter.remove()
                }
            }
            if (scopeEpochs.isEmpty()) {
                ackIter.remove()
            }
        }
    }

    private fun applyTombstones(
        durable: List<PersistedOutboxEntry>,
        ackedMessages: Map<String, Set<String>>,
        cancelledScopes: Set<String>
    ): List<PersistedOutboxEntry> {
        if (ackedMessages.isEmpty() && cancelledScopes.isEmpty()) return durable
        return durable.filterNot { entry ->
            val candidates = entryScopeCandidates(entry.conversationID)
            if (candidates.any { it in cancelledScopes }) return@filterNot true
            val scopes = ackedMessages[entry.messageID] ?: return@filterNot false
            candidates.any { it in scopes }
        }
    }

    private fun entryScopeCandidates(conversationID: String): List<String> {
        val normalized = conversationID.trim().lowercase()
        val derivedPeerID = ContactIdentityResolver.fingerprintFromContactConversationId(normalized)
            ?.take(16)
            ?: ContactIdentityResolver.peerIdForNoiseKeyHex(normalized)
        return if (derivedPeerID != null && derivedPeerID != normalized) {
            listOf(normalized, derivedPeerID)
        } else {
            listOf(normalized)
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
