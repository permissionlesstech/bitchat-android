package com.bitchat.android.board

import android.content.Context
import android.util.Log
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** What to do with a board packet after offering it to [BoardStore]. */
enum class BoardIngestResult {
    /** New. Also returned when a limit kept it out of this store: other devices may have room. */
    ACCEPTED,
    /** Already known, still worth relaying. */
    DUPLICATE,
    /** Expired, deleted or not credible. Must not be relayed. */
    REJECTED
}

/**
 * The notices this phone carries for the mesh, and the deletions it knows of.
 *
 * Notices live for up to seven days, much longer than chat messages, so they are kept on disk and
 * offered to others through gossip sync until they expire. A deletion is kept until the notice it
 * deletes would have expired, or old copies would bring the notice back. Limits match iOS
 * `BoardStore`.
 *
 * Stores the signed packets as they were received: sync identifies a packet by its bytes, so every
 * carrier must pass on the same ones. The file is not encrypted, like [GossipMessageArchive],
 * because everything in it is public. It is excluded from backups.
 *
 * [GossipMessageArchive]: com.bitchat.android.sync.GossipMessageArchive
 */
class BoardStore internal constructor(
    private val file: File,
    private val clockMs: () -> Long = System::currentTimeMillis,
    ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private class StoredPost(val post: BoardPost, val packet: BitchatPacket)

    private class StoredTombstone(
        val tombstone: BoardTombstone,
        val packet: BitchatPacket,
        val retainUntilMs: Long,
        /** We never had the notice it deletes. Anyone can make these up, so they are limited. */
        val isOrphan: Boolean
    )

    /** One packet as it is in the file. */
    private class SavedEntry(val packetBytes: ByteArray, val retainUntilMs: Long, val isOrphan: Boolean)

    private val lock = Any()
    private var isLoaded = false
    private val storedPosts = ArrayList<StoredPost>()
    private val storedTombstones = ArrayList<StoredTombstone>()

    /** Held while the file is read or written. Always taken before [lock]. */
    private val fileLock = Any()
    private val saveRequests = Channel<Unit>(Channel.CONFLATED)

    private val _posts = MutableStateFlow<List<BoardPost>>(emptyList())

    /** Notices for every board, in no particular order. May contain expired ones until [prune]. */
    val posts: StateFlow<List<BoardPost>> = _posts.asStateFlow()

    init {
        ioScope.launch {
            synchronized(fileLock) { load() }
            for (request in saveRequests) save()
        }
    }

    /**
     * Offers a packet received from the mesh or made here. [wire] must be its decoded payload, with
     * a signature that has been checked.
     */
    fun ingest(wire: BoardWire, packet: BitchatPacket): BoardIngestResult {
        synchronized(lock) {
            val result = ingestLocked(wire, packet, clockMs())
            if (result == BoardIngestResult.ACCEPTED) changedLocked()
            return result
        }
    }

    /** Signed packets of all live notices and deletions, for gossip sync. */
    fun syncCandidates(): List<BitchatPacket> = synchronized(lock) {
        if (pruneLocked(clockMs())) changedLocked()
        storedPosts.map { it.packet } + storedTombstones.map { it.packet }
    }

    /** Drops what has expired. */
    fun prune() {
        synchronized(lock) {
            if (pruneLocked(clockMs())) changedLocked()
        }
    }

    /** Panic wipe. Memory is clear on return; the file is deleted shortly after. */
    fun wipe() {
        synchronized(lock) {
            isLoaded = true
            storedPosts.clear()
            storedTombstones.clear()
            changedLocked()
        }
    }

    private fun changedLocked() {
        _posts.value = storedPosts.map { it.post }
        saveRequests.trySend(Unit)
    }

    private fun ingestLocked(
        wire: BoardWire,
        packet: BitchatPacket,
        nowMs: Long,
        saved: SavedEntry? = null
    ): BoardIngestResult {
        if (packet.payload.size > BoardWire.MAX_PAYLOAD_BYTES ||
            (packet.wirePayload?.bytes?.size ?: 0) > BoardWire.MAX_PAYLOAD_BYTES
        ) return BoardIngestResult.REJECTED
        pruneLocked(nowMs)
        return when (wire) {
            is BoardPost -> ingestPostLocked(wire, packet, nowMs)
            is BoardTombstone -> ingestTombstoneLocked(wire, packet, nowMs, saved)
        }
    }

    private fun ingestPostLocked(post: BoardPost, packet: BitchatPacket, nowMs: Long): BoardIngestResult {
        if (!isCredible(post, nowMs)) return BoardIngestResult.REJECTED
        if (storedTombstones.any { it.tombstone.deletes(post) }) return BoardIngestResult.REJECTED
        if (storedPosts.any { it.post.postID.contentEquals(post.postID) }) return BoardIngestResult.DUPLICATE

        storedPosts.add(StoredPost(post, packet))
        evictOldestPostsLocked(MAX_POSTS_PER_AUTHOR) { it.isBy(post.authorSigningKey) }
        evictOldestPostsLocked(MAX_POSTS) { true }
        return BoardIngestResult.ACCEPTED
    }

    private fun evictOldestPostsLocked(limit: Int, counts: (BoardPost) -> Boolean) {
        val candidates = storedPosts.filter { counts(it.post) }
        if (candidates.size <= limit) return
        val victims = candidates.sortedBy { it.post.createdAtMs }.take(candidates.size - limit).toSet()
        storedPosts.removeAll { it in victims }
    }

    private fun ingestTombstoneLocked(
        tombstone: BoardTombstone,
        packet: BitchatPacket,
        nowMs: Long,
        saved: SavedEntry?
    ): BoardIngestResult {
        // Compared by author as well: a forged deletion of someone else's notice must not keep
        // out the real one.
        if (storedTombstones.any {
                it.tombstone.postID.contentEquals(tombstone.postID) &&
                    it.tombstone.isBy(tombstone.authorSigningKey)
            }
        ) return BoardIngestResult.DUPLICATE

        // The sender chooses the time of deletion, so our own clock limits it too.
        val latestDeletion = (nowMs + CLOCK_SKEW_MS).toULong()
        val longestRetentionMs =
            minOf(tombstone.deletedAtMs, latestDeletion).toLong() + BoardWire.MAX_LIFETIME_MS
        val target = storedPosts.firstOrNull { it.post.postID.contentEquals(tombstone.postID) }
        val retainUntilMs = when {
            target != null -> {
                if (!tombstone.deletes(target.post)) return BoardIngestResult.REJECTED
                target.post.expiresAtMs.toLong()
            }
            saved != null -> minOf(saved.retainUntilMs, longestRetentionMs)
            else -> longestRetentionMs
        }
        if (retainUntilMs <= nowMs) return BoardIngestResult.REJECTED

        if (target != null) {
            storedPosts.remove(target)
            storedTombstones.removeAll { it.tombstone.postID.contentEquals(tombstone.postID) }
        }
        val isOrphan = target == null && saved?.isOrphan != false
        addTombstoneLocked(StoredTombstone(tombstone, packet, retainUntilMs, isOrphan))
        return BoardIngestResult.ACCEPTED
    }

    private fun addTombstoneLocked(entry: StoredTombstone) {
        storedTombstones.add(entry)
        val perAuthorLimit =
            if (entry.isOrphan) MAX_ORPHAN_TOMBSTONES_PER_AUTHOR else MAX_NON_ORPHAN_TOMBSTONES_PER_AUTHOR
        val totalLimit = if (entry.isOrphan) MAX_ORPHAN_TOMBSTONES else MAX_NON_ORPHAN_TOMBSTONES
        evictOldestTombstonesLocked(entry.isOrphan, perAuthorLimit) { it.isBy(entry.tombstone.authorSigningKey) }
        evictOldestTombstonesLocked(entry.isOrphan, totalLimit) { true }
    }

    private fun evictOldestTombstonesLocked(
        isOrphan: Boolean,
        limit: Int,
        counts: (BoardTombstone) -> Boolean
    ) {
        val candidates = storedTombstones.filter { it.isOrphan == isOrphan && counts(it.tombstone) }
        if (candidates.size <= limit) return
        // Listed in the order received (FIFO) so 7-day churn cannot evict short-lived honest deletions first.
        val victims = candidates.take(candidates.size - limit).toSet()
        storedTombstones.removeAll { it in victims }
    }

    private fun pruneLocked(nowMs: Long): Boolean {
        val now = nowMs.toULong()
        val postsChanged = storedPosts.removeAll { it.post.expiresAtMs <= now }
        return storedTombstones.removeAll { it.retainUntilMs <= nowMs } || postsChanged
    }

    /** Merges the file into what has arrived since the process started. */
    private fun load() {
        val saved = try {
            readFile()
        } catch (e: IOException) {
            Log.w(TAG, "Could not read saved notices: ${e.javaClass.simpleName}")
            emptyList()
        }.mapNotNull { entry ->
            val packet = BitchatPacket.fromBinaryData(entry.packetBytes)
                ?.takeIf { it.type == MessageType.BOARD_POST.value } ?: return@mapNotNull null
            val wire = BoardWire.decode(packet.payload)?.takeIf { it.hasValidSignature() }
                ?: return@mapNotNull null
            Triple(wire, packet, entry)
        }
        synchronized(lock) {
            if (isLoaded) return
            isLoaded = true
            val nowMs = clockMs()
            for ((wire, packet, entry) in saved) {
                if (wire is BoardPost) ingestLocked(wire, packet, nowMs, entry)
            }
            val startupTombstones = storedTombstones.toList()
            storedTombstones.clear()
            for ((wire, packet, entry) in saved) {
                if (wire is BoardTombstone) ingestLocked(wire, packet, nowMs, entry)
            }
            for (entry in startupTombstones) {
                if (entry.retainUntilMs <= nowMs) continue
                val existingIndex = storedTombstones.indexOfFirst {
                    it.tombstone.postID.contentEquals(entry.tombstone.postID) &&
                        it.tombstone.isBy(entry.tombstone.authorSigningKey)
                }
                if (existingIndex < 0) {
                    addTombstoneLocked(entry)
                    continue
                }
                val existing = storedTombstones[existingIndex]
                val preferred = if (entry.tombstone.deletedAtMs > existing.tombstone.deletedAtMs) entry else existing
                when {
                    existing.isOrphan && !entry.isOrphan -> {
                        storedTombstones.removeAt(existingIndex)
                        addTombstoneLocked(
                            StoredTombstone(preferred.tombstone, preferred.packet, entry.retainUntilMs, isOrphan = false)
                        )
                    }
                    existing.isOrphan == entry.isOrphan && entry.retainUntilMs > existing.retainUntilMs -> {
                        storedTombstones[existingIndex] = StoredTombstone(
                            preferred.tombstone,
                            preferred.packet,
                            entry.retainUntilMs,
                            existing.isOrphan
                        )
                    }
                }
            }
            changedLocked()
        }
    }

    private fun readFile(): List<SavedEntry> {
        if (!file.exists()) return emptyList()
        var remaining = minOf(file.length(), MAX_FILE_BYTES)
        if (remaining < HEADER_BYTES) return emptyList()
        val entries = ArrayList<SavedEntry>()
        DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
            try {
                if (input.readInt() != MAGIC || input.readByte() != VERSION) return emptyList()
                remaining -= HEADER_BYTES
                while (remaining >= ENTRY_HEADER_BYTES) {
                    val retainUntilMs = input.readLong()
                    val isOrphan = input.readBoolean()
                    val length = input.readInt()
                    remaining -= ENTRY_HEADER_BYTES
                    if (length <= 0 || length.toLong() > remaining) break
                    if (length > MAX_ENTRY_BYTES) {
                        if (input.skipBytes(length) != length) break
                        remaining -= length
                        continue
                    }
                    val packetBytes = ByteArray(length)
                    input.readFully(packetBytes)
                    remaining -= length
                    entries.add(SavedEntry(packetBytes, retainUntilMs, isOrphan))
                }
            } catch (_: EOFException) {
                // File shrank while reading; keep entries decoded cleanly so far.
            }
        }
        return entries
    }

    private fun save() = synchronized(fileLock) {
        val entries = synchronized(lock) {
            storedPosts.map { Triple(it.packet, it.post.expiresAtMs.toLong(), false) } +
                storedTombstones.map { Triple(it.packet, it.retainUntilMs, it.isOrphan) }
        }
        val temporary = File("${file.path}.tmp")
        try {
            var writtenCount = 0
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { output ->
                output.writeInt(MAGIC)
                output.writeByte(VERSION.toInt())
                for ((packet, retainUntilMs, isOrphan) in entries) {
                    val encoded = packet.toBinaryData(padding = false) ?: continue
                    if (encoded.size !in 1..MAX_ENTRY_BYTES) continue
                    output.writeLong(retainUntilMs)
                    output.writeBoolean(isOrphan)
                    output.writeInt(encoded.size)
                    output.write(encoded)
                    writtenCount++
                }
            }
            if (writtenCount == 0) {
                Files.deleteIfExists(temporary.toPath())
                Files.deleteIfExists(file.toPath())
                return
            }
            file.parentFile?.mkdirs()
            FileOutputStream(temporary).use { output ->
                output.write(bytes.toByteArray())
                output.fd.sync()
            }
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            Unit
        } catch (e: IOException) {
            Log.w(TAG, "Could not save notices: ${e.javaClass.simpleName}")
            temporary.delete()
            Unit
        }
    }

    companion object {
        private const val TAG = "BoardStore"
        const val MAX_POSTS = 200
        const val MAX_POSTS_PER_AUTHOR = 5
        internal const val MAX_NON_ORPHAN_TOMBSTONES = 100
        internal const val MAX_NON_ORPHAN_TOMBSTONES_PER_AUTHOR = 10
        internal const val MAX_ORPHAN_TOMBSTONES = 100
        internal const val MAX_ORPHAN_TOMBSTONES_PER_AUTHOR = 5
        /** How far ahead of ours an author's clock may be. */
        internal const val CLOCK_SKEW_MS = 60 * 60 * 1000L

        private const val MAGIC = 0x42434E42 // "BCNB"
        private const val VERSION: Byte = 1
        private const val HEADER_BYTES = Int.SIZE_BYTES + 1
        /** When it can be forgotten, whether it is an orphan, and how long the packet is. */
        private const val ENTRY_HEADER_BYTES = Long.SIZE_BYTES + 1 + Int.SIZE_BYTES
        /** Covers a max [BoardWire.MAX_PAYLOAD_BYTES] payload plus max 255-hop v2 outer frame. */
        internal const val MAX_ENTRY_BYTES = 4096
        internal const val MAX_FILE_BYTES = 4 * 1024 * 1024L

        fun open(context: Context): BoardStore =
            BoardStore(File(File(context.noBackupFilesDir, "board"), "notices.bin"))

        /** Whether [post] has not expired and its times are possible. */
        internal fun isCredible(post: BoardPost, nowMs: Long): Boolean {
            val latestCreation = nowMs + CLOCK_SKEW_MS
            return post.expiresAtMs > nowMs.toULong() &&
                post.createdAtMs <= latestCreation.toULong() &&
                post.expiresAtMs <= (latestCreation + BoardWire.MAX_LIFETIME_MS).toULong()
        }
    }
}

private fun BoardTombstone.deletes(post: BoardPost): Boolean =
    postID.contentEquals(post.postID) && isBy(post.authorSigningKey)
