package com.bitchat.android.conversations

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.bitchat.android.model.BitchatMessage
import java.io.File
import java.security.MessageDigest

internal class AttachmentCandidate(val pathHash: ByteArray, val canonicalPath: String)

/**
 * Tracks which stored files messages use, so a file is deleted once nothing needs it any more:
 * no message, and no deletion that can still be undone.
 */
internal class ConversationAttachments(
    private val applicationContext: Context,
    private val storageCipher: ConversationStorageCipher
) {
    fun register(db: SQLiteDatabase, message: BitchatMessage) {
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

    /** The files of [messageIDs], to be read before those messages are deleted. */
    fun candidates(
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
     * [pendingDeletions] returns it later. What [ignoredDeletionID] kept does not count.
     */
    fun unreferencedPaths(
        db: SQLiteDatabase,
        candidates: Collection<AttachmentCandidate>,
        ignoredDeletionID: String? = null
    ): Set<String> = candidates
        .filterNot { candidate ->
            isInUse(db, candidate.pathHash, countPending = true, ignoredDeletionID)
        }
        .mapTo(linkedSetOf(), AttachmentCandidate::canonicalPath)

    /** Keeps [path] for as long as the deletion [deletionID] can be undone. */
    fun rememberPendingDeletion(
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
     * The files kept for [deletionID] that nothing else uses: no message and no other deletion that
     * can still be undone. With a null [deletionID], as on start, when no deletion can be undone any
     * more, the files of every deletion that no message uses.
     */
    fun pendingDeletions(db: SQLiteDatabase, deletionID: String?): Set<String> {
        val candidates = db.query(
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
        return if (deletionID != null) {
            unreferencedPaths(db, candidates, ignoredDeletionID = deletionID)
        } else {
            candidates
                .filterNot { isInUse(db, it.pathHash, countPending = false) }
                .mapTo(linkedSetOf(), AttachmentCandidate::canonicalPath)
        }
    }

    /** Forgets what [rememberPendingDeletion] kept for [deletionID], or for every deletion. */
    fun forgetPendingDeletions(db: SQLiteDatabase, deletionID: String?) {
        db.delete(
            "pending_media_deletions",
            deletionID?.let { "deletion_id = ?" },
            deletionID?.let { arrayOf(it) }
        )
    }

    private fun isInUse(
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
    fun appOwnedFiles(): List<String> =
        appOwnedRoots().flatMap { root -> root.walkTopDown().filter(File::isFile).map(File::getPath) }

    fun appOwnedCanonicalPath(value: String): String? {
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
}
