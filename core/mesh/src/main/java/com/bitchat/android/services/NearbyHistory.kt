package com.bitchat.android.services

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Date
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** What was stored of the public mesh chat, in the order it arrived. */
data class NearbySnapshot(
    val messages: List<BitchatMessage>,
    /** Everything that must not appear again although a peer may still send it. See [PublicMessageKeys]. */
    val forgottenKeys: Set<String>,
    /** False if something is stored that could not be read, now at least. */
    val isComplete: Boolean = true
)

internal class NearbyChange(
    val orphanedMediaPaths: Set<String> = emptySet(),
    /** Messages given up so that a new one fits. */
    val evictedMessageIDs: Set<String> = emptySet()
)

/**
 * The stored history of the public mesh chat ("Nearby"), the same for every type of message.
 *
 * One rule decides how long anything is kept: [RETENTION_MS] after it was sent, the time for which
 * peers pass public messages on. The message and its file go together. Everything but the ID, the
 * time, the size and a hash of the file path of a message is encrypted.
 *
 * The key for that is stored here as well, encrypted by the key of the conversation database.
 * Unlocking one key at the start instead of a thousand messages keeps the start fast, because
 * [storageCipher] works in the secure hardware of the device. Without that key this one is lost too.
 *
 * Runs on the writer thread of [ConversationRepository], which deletes the files returned here
 * once the transaction that gave them up is committed.
 */
internal class NearbyHistory(
    private val database: ConversationDatabase,
    private val storageCipher: ConversationStorageCipher,
    private val maxMediaBytes: Long
) {
    companion object {
        const val RETENTION_MS = BroadcastPacketPolicy.PUBLIC_MESSAGE_MAX_AGE_MS

        private const val FUTURE_SKEW_MS = BroadcastPacketPolicy.PUBLIC_PACKET_FUTURE_SKEW_MS
        private const val EXPIRED_MEDIA_PREFIX = "nearby:"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private val KEY_AAD = "nearby-key".toByteArray(Charsets.UTF_8)

        /** Why a message that was under way when the app ended is shown as failed. */
        const val INTERRUPTED = "interrupted"

        fun isRetained(sentAt: Long, nowMs: Long): Boolean =
            sentAt in (nowMs - RETENTION_MS)..(nowMs + FUTURE_SKEW_MS)
    }

    private class Row(
        val id: String,
        val sentAt: Long,
        /** Null if it cannot be read. */
        val message: BitchatMessage?,
        val pathHash: ByteArray?
    )

    /** Only ever set to what the database holds. */
    private var cachedKey: SecretKey? = null

    /** Places in the order of arrival of streams that are not stored before they end. */
    private val reservedSequences = mutableMapOf<String, Long>()

    fun createTables(db: SQLiteDatabase) {
        cachedKey = null
        db.execSQL("CREATE TABLE IF NOT EXISTS nearby_key (key_ciphertext BLOB NOT NULL)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS nearby_messages (
                arrival_sequence INTEGER PRIMARY KEY,
                message_id TEXT UNIQUE NOT NULL,
                sent_at INTEGER NOT NULL,
                path_hash BLOB,
                byte_size INTEGER NOT NULL DEFAULT 0,
                payload_ciphertext BLOB NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS nearby_forgotten (
                forgotten_id INTEGER PRIMARY KEY,
                expires_at INTEGER NOT NULL,
                keys_ciphertext BLOB NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE TABLE IF NOT EXISTS nearby_upgrade (upgraded_at INTEGER NOT NULL)")
    }

    /**
     * Earlier versions kept no history of their own and showed the text messages of the sync
     * archive instead. [importArchived] takes those over once.
     */
    fun rememberUpgrade(db: SQLiteDatabase, nowMs: Long) {
        db.insertOrThrow("nearby_upgrade", null, ContentValues().apply { put("upgraded_at", nowMs) })
    }

    fun deleteAllLocked(db: SQLiteDatabase) {
        cachedKey = null
        reservedSequences.clear()
        db.delete("nearby_key", null, null)
        db.delete("nearby_messages", null, null)
        db.delete("nearby_forgotten", null, null)
        db.delete("nearby_upgrade", null, null)
    }

    /**
     * Everything still worth showing. What expired is deleted. What cannot be read waits for that
     * too, as the next start may succeed. Transfers live in memory, so one that was under way in an
     * earlier process has failed.
     */
    fun load(nowMs: Long): Pair<NearbySnapshot, NearbyChange> =
        database.writableDatabase.inTransaction {
            forgetExpiredKeysLocked(this, nowMs)
            val (current, expired) = rows(this).partition { isRetained(it.sentAt, nowMs) }
            val readable = current.filter { it.message != null }
            val surplus = readable.dropLast(AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES)
            forgetLocked(this, surplus.flatMap { PublicMessageKeys.of(it.message!!) }, nowMs)
            val orphans = deleteLocked(this, expired + surplus)
            val isUsable = hasUsableKeyLocked(this)
            val messages = readable.drop(surplus.size).mapNotNull(Row::message).map { message ->
                if (!message.deliveryStatus.isUnderWay()) return@map message
                message.copy(deliveryStatus = DeliveryStatus.Failed(INTERRUPTED))
                    .also { putLocked(this, it) }
            }
            NearbySnapshot(
                messages,
                forgottenKeys(this),
                isComplete = isUsable && readable.size == current.size
            ) to NearbyChange(orphans)
        }

    /** Keeps the place in the order of arrival for a stream that [record] stores once it ended. */
    fun reserve(messageID: String) {
        reservedSequences[messageID] = nextSequence(database.writableDatabase)
    }

    /** Adds [message], or replaces the one with its ID where it is. */
    fun record(message: BitchatMessage, nowMs: Long): NearbyChange =
        database.writableDatabase.inTransaction {
            if (!isRetained(message.timestamp.time, nowMs)) return@inTransaction NearbyChange()
            val replaced = rows(this, "message_id = ?", arrayOf(message.id))
            val size = putLocked(this, message)
            val evicted = if (size > 0) evictMediaLocked(this, message.id, nowMs) else emptyList()
            NearbyChange(
                orphanedMediaPaths = unreferencedLocked(this, replaced + evicted),
                evictedMessageIDs = evicted.mapTo(linkedSetOf(), Row::id)
            )
        }

    /** Removes [messageIDs] with their files. [forgottenKeys] stay unwelcome while peers may repeat them. */
    fun forget(messageIDs: Set<String>, forgottenKeys: Set<String>, nowMs: Long): NearbyChange =
        database.writableDatabase.inTransaction {
            reservedSequences.keys.removeAll(messageIDs)
            forgetLocked(this, forgottenKeys, nowMs)
            val stored = messageIDs.flatMap { rows(this, "message_id = ?", arrayOf(it)) }
            NearbyChange(deleteLocked(this, stored) + expiredMediaLocked(this, messageIDs))
        }

    /** Removes everything. [forgottenKeys] name what was on screen without being stored. */
    fun clear(forgottenKeys: Set<String>, nowMs: Long): NearbyChange =
        database.writableDatabase.inTransaction {
            reservedSequences.clear()
            val stored = rows(this)
            forgetLocked(
                this,
                forgottenKeys + stored.mapNotNull(Row::message).flatMap(PublicMessageKeys::of),
                nowMs
            )
            NearbyChange(deleteLocked(this, stored) + expiredMediaLocked(this, messageIDs = null))
        }

    /**
     * Deletes what is too old. The chat may still show it until the app ends, so its files wait
     * for [forget], [clear] or the next start.
     */
    fun expire(nowMs: Long) = database.writableDatabase.inTransaction {
        forgetExpiredKeysLocked(this, nowMs)
        val expired = rows(this, "sent_at < ?", arrayOf((nowMs - RETENTION_MS).toString()))
        filesOf(expired).forEach { (row, path) ->
            database.rememberPendingMediaDeletionLocked(this, EXPIRED_MEDIA_PREFIX + row.id, path)
        }
        deleteLocked(this, expired)
        Unit
    }

    /**
     * Takes over [messages] of the sync archive that are older than this history, ahead of what it
     * holds. Returns the ones that were new to it.
     */
    fun importArchived(messages: List<BitchatMessage>, nowMs: Long): List<BitchatMessage> =
        database.writableDatabase.inTransaction {
            delete("nearby_upgrade", "upgraded_at < ?", arrayOf((nowMs - RETENTION_MS).toString()))
            val upgradedAt = rawQuery("SELECT MAX(upgraded_at) FROM nearby_upgrade", null).use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
            } ?: return@inTransaction emptyList()
            val older = messages.filter {
                it.timestamp.time <= upgradedAt && isRetained(it.timestamp.time, nowMs)
            }
            if (older.isEmpty()) return@inTransaction emptyList()
            val known = forgottenKeys(this) +
                rows(this).mapNotNull(Row::message).flatMap(PublicMessageKeys::of)
            val new = older
                .filter { message -> PublicMessageKeys.of(message).none { it in known } }
                .sortedBy { it.timestamp.time }
            val first = rawQuery("SELECT MIN(arrival_sequence) FROM nearby_messages", null).use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L
            }
            new.forEachIndexed { index, message ->
                putLocked(this, message, sequence = first - new.size + index)
            }
            new
        }

    /** Whether nothing stored refers to the file of [message], so that it can be deleted. */
    fun unusedMedia(message: BitchatMessage): NearbyChange = NearbyChange(
        unreferencedLocked(
            database.writableDatabase,
            listOf(Row(message.id, message.timestamp.time, message, pathHash(message)))
        )
    )

    /** Returns the size of the file. */
    private fun putLocked(db: SQLiteDatabase, message: BitchatMessage, sequence: Long? = null): Long {
        val path = pathOf(message)
        val size = path?.let { File(it).takeIf(File::isFile)?.length() } ?: 0L
        val values = ContentValues().apply {
            put("sent_at", message.timestamp.time)
            put("path_hash", path?.let(::sha256))
            put("byte_size", size)
            put("payload_ciphertext", encrypt(message, dataKey(db)))
        }
        val updated = db.update("nearby_messages", values, "message_id = ?", arrayOf(message.id))
        if (updated == 0) {
            values.put("message_id", message.id)
            values.put(
                "arrival_sequence",
                sequence ?: reservedSequences[message.id] ?: nextSequence(db)
            )
            db.insertOrThrow("nearby_messages", null, values)
        }
        reservedSequences.remove(message.id)
        return size
    }

    private fun nextSequence(db: SQLiteDatabase): Long {
        val stored = db.rawQuery("SELECT IFNULL(MAX(arrival_sequence), 0) FROM nearby_messages", null).use {
            it.moveToFirst()
            it.getLong(0)
        }
        return maxOf(stored, reservedSequences.values.maxOrNull() ?: 0L) + 1
    }

    private fun rows(
        db: SQLiteDatabase,
        selection: String? = null,
        args: Array<String>? = null
    ): List<Row> = db.query(
        "nearby_messages",
        arrayOf("message_id", "sent_at", "path_hash", "payload_ciphertext"),
        selection, args, null, null, "arrival_sequence ASC"
    ).use { cursor ->
        val key by lazy { runCatching { dataKey(db) } }
        buildList {
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                val sentAt = cursor.getLong(1)
                val message = runCatching {
                    decrypt(id, Date(sentAt), cursor.getBlob(3), key.getOrThrow())
                }.getOrNull()
                add(Row(id, sentAt, message, if (cursor.isNull(2)) null else cursor.getBlob(2)))
            }
        }
    }

    /** Gives up the oldest files until the rest fit, but never the message that was just added. */
    private fun evictMediaLocked(db: SQLiteDatabase, newestID: String, nowMs: Long): List<Row> {
        var surplus = db.rawQuery("SELECT TOTAL(byte_size) FROM nearby_messages", null).use {
            it.moveToFirst()
            it.getLong(0)
        } - maxMediaBytes
        if (surplus <= 0) return emptyList()
        val evictedIDs = db.rawQuery(
            "SELECT message_id, byte_size FROM nearby_messages " +
                "WHERE byte_size > 0 AND message_id <> ? ORDER BY arrival_sequence ASC",
            arrayOf(newestID)
        ).use { cursor ->
            buildList {
                while (surplus > 0 && cursor.moveToNext()) {
                    add(cursor.getString(0))
                    surplus -= cursor.getLong(1)
                }
            }
        }
        val evicted = evictedIDs.flatMap { rows(db, "message_id = ?", arrayOf(it)) }
        forgetLocked(db, evicted.mapNotNull(Row::message).flatMap(PublicMessageKeys::of), nowMs)
        evictedIDs.forEach { db.delete("nearby_messages", "message_id = ?", arrayOf(it)) }
        return evicted
    }

    /** Returns the files that nothing refers to any more. */
    private fun deleteLocked(db: SQLiteDatabase, rows: List<Row>): Set<String> {
        rows.forEach { db.delete("nearby_messages", "message_id = ?", arrayOf(it.id)) }
        return unreferencedLocked(db, rows)
    }

    private fun unreferencedLocked(db: SQLiteDatabase, rows: List<Row>): Set<String> =
        database.unreferencedAttachmentPathsLocked(
            db,
            filesOf(rows).map { (row, path) -> AttachmentCandidate(row.pathHash ?: sha256(path), path) }
        )

    /** The files of [rows]. For a message that cannot be read, the hash of the path finds it. */
    private fun filesOf(rows: List<Row>): List<Pair<Row, String>> {
        val unreadable = rows.filter { it.message == null && it.pathHash != null }
        val pathsByHash = if (unreadable.isEmpty()) emptyMap()
        else database.appOwnedFiles().associateBy { sha256(it).toList() }
        return rows.mapNotNull { row ->
            val path = row.message?.let(::pathOf) ?: pathsByHash[row.pathHash?.toList()]
            path?.let { row to it }
        }
    }

    /** The files [expire] left for [messageIDs], or all of them if null. */
    private fun expiredMediaLocked(db: SQLiteDatabase, messageIDs: Set<String>?): Set<String> {
        val deletionIDs = db.query(
            true, "pending_media_deletions", arrayOf("deletion_id"),
            "deletion_id LIKE '$EXPIRED_MEDIA_PREFIX%'", null, null, null, null, null
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }.filter { messageIDs == null || it.removePrefix(EXPIRED_MEDIA_PREFIX) in messageIDs }
        return deletionIDs.flatMapTo(linkedSetOf()) { deletionID ->
            database.pendingMediaDeletions(deletionID)
                .also { database.forgetPendingMediaDeletions(deletionID) }
        }
    }

    private fun forgetExpiredKeysLocked(db: SQLiteDatabase, nowMs: Long) {
        db.delete("nearby_forgotten", "expires_at <= ?", arrayOf(nowMs.toString()))
    }

    private fun forgetLocked(db: SQLiteDatabase, keys: Collection<String>, nowMs: Long) {
        if (keys.isEmpty()) return
        val expiresAt = nowMs + RETENTION_MS + FUTURE_SKEW_MS
        db.insertOrThrow(
            "nearby_forgotten",
            null,
            ContentValues().apply {
                put("expires_at", expiresAt)
                put(
                    "keys_ciphertext",
                    seal(
                        JSONArray(keys.toSet()).toString().toByteArray(Charsets.UTF_8),
                        forgottenAad(expiresAt),
                        dataKey(db)
                    )
                )
            }
        )
    }

    private fun forgottenKeys(db: SQLiteDatabase): Set<String> =
        db.query(
            "nearby_forgotten", arrayOf("expires_at", "keys_ciphertext"),
            null, null, null, null, "forgotten_id ASC"
        ).use { cursor ->
            val key by lazy { runCatching { dataKey(db) } }
            buildSet {
                while (cursor.moveToNext()) {
                    runCatching {
                        val json = open(cursor.getBlob(1), forgottenAad(cursor.getLong(0)), key.getOrThrow())
                        addAll(JSONArray(json.toString(Charsets.UTF_8)).strings())
                    }
                }
            }
        }

    private fun pathOf(message: BitchatMessage): String? =
        message.takeIf { it.type in MEDIA_MESSAGE_TYPES }
            ?.let { database.appOwnedCanonicalPath(it.content) }

    private fun pathHash(message: BitchatMessage): ByteArray? = pathOf(message)?.let(::sha256)

    private fun sha256(path: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(path.toByteArray(Charsets.UTF_8))

    private fun DeliveryStatus?.isUnderWay(): Boolean =
        this is DeliveryStatus.Sending || this is DeliveryStatus.PartiallyDelivered

    // MARK: - Encryption

    /** Creates the key if there is none. Throws if there is one that cannot be unlocked. */
    private fun dataKey(db: SQLiteDatabase): SecretKey {
        cachedKey?.let { return it }
        val stored = db.query("nearby_key", arrayOf("key_ciphertext"), null, null, null, null, null).use {
            if (it.moveToFirst()) it.getBlob(0) else null
        }
        if (stored != null) {
            return SecretKeySpec(storageCipher.decrypt(stored, KEY_AAD), "AES").also { cachedKey = it }
        }
        // Not cached yet, as the transaction may still fail.
        val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
        db.insertOrThrow(
            "nearby_key", null,
            ContentValues().apply { put("key_ciphertext", storageCipher.encrypt(bytes, KEY_AAD)) }
        )
        return SecretKeySpec(bytes, "AES")
    }

    /** Replaces a key that cannot be unlocked once nothing is left that needs it. */
    private fun hasUsableKeyLocked(db: SQLiteDatabase): Boolean {
        if (runCatching { dataKey(db) }.isSuccess) return true
        val isUnused = listOf("nearby_messages", "nearby_forgotten").all { table ->
            db.rawQuery("SELECT NOT EXISTS (SELECT 1 FROM $table)", null).use {
                it.moveToFirst() && it.getInt(0) == 1
            }
        }
        if (!isUnused) return false
        db.delete("nearby_key", null, null)
        return runCatching { dataKey(db) }.isSuccess
    }

    private fun seal(plaintext: ByteArray, associatedData: ByteArray, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == GCM_IV_BYTES) { "Unexpected AES-GCM IV length" }
        cipher.updateAAD(associatedData)
        return cipher.iv + cipher.doFinal(plaintext)
    }

    private fun open(envelope: ByteArray, associatedData: ByteArray, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, envelope, 0, GCM_IV_BYTES)
        )
        cipher.updateAAD(associatedData)
        return cipher.doFinal(envelope, GCM_IV_BYTES, envelope.size - GCM_IV_BYTES)
    }

    private fun messageAad(messageID: String) = "nearby:$messageID".toByteArray(Charsets.UTF_8)
    private fun forgottenAad(expiresAt: Long) = "nearby-forgotten:$expiresAt".toByteArray(Charsets.UTF_8)

    private fun encrypt(message: BitchatMessage, key: SecretKey): ByteArray {
        val json = JSONObject()
            .put("type", message.type.name)
            .put("sender", message.sender)
            .put("content", message.content)
            .put("author", message.author.name)
            .put("is_relay", message.isRelay)
            .put("is_bridged", message.isBridged)
            .putOpt("original_sender", message.originalSender)
            .putOpt("sender_peer_id", message.senderPeerID)
            .putOpt("sender_nostr_pubkey", message.senderNostrPubkey)
            .putOpt("mentions", message.mentions?.let(::JSONArray))
            .putOpt("pow_difficulty", message.powDifficulty)
            .putOpt("wire_message_id", message.wireMessageID)
            .putOpt("bridge_radio_message_id_hint", message.bridgeRadioMessageIdHint)
            .putOpt("delivery", message.deliveryStatus?.let(::deliveryJson))
        return seal(json.toString().toByteArray(Charsets.UTF_8), messageAad(message.id), key)
    }

    private fun decrypt(
        messageID: String,
        sentAt: Date,
        ciphertext: ByteArray,
        key: SecretKey
    ): BitchatMessage {
        val json = JSONObject(open(ciphertext, messageAad(messageID), key).toString(Charsets.UTF_8))
        return BitchatMessage(
            id = messageID,
            sender = json.getString("sender"),
            content = json.getString("content"),
            type = BitchatMessageType.valueOf(json.getString("type")),
            timestamp = sentAt,
            isRelay = json.getBoolean("is_relay"),
            originalSender = json.stringOrNull("original_sender"),
            senderPeerID = json.stringOrNull("sender_peer_id"),
            mentions = json.optJSONArray("mentions")?.strings(),
            deliveryStatus = json.optJSONObject("delivery")?.let(::deliveryStatus),
            powDifficulty = if (json.has("pow_difficulty")) json.getInt("pow_difficulty") else null,
            senderNostrPubkey = json.stringOrNull("sender_nostr_pubkey"),
            wireMessageID = json.stringOrNull("wire_message_id"),
            isBridged = json.getBoolean("is_bridged"),
            bridgeRadioMessageIdHint = json.stringOrNull("bridge_radio_message_id_hint"),
            author = MessageAuthor.valueOf(json.getString("author"))
        )
    }

    private fun deliveryJson(status: DeliveryStatus): JSONObject = JSONObject().apply {
        when (status) {
            is DeliveryStatus.Sending, is DeliveryStatus.PartiallyDelivered -> put("kind", "under_way")
            is DeliveryStatus.Sent -> put("kind", "sent")
            is DeliveryStatus.Delivered -> put("kind", "delivered").put("who", status.to).put("at", status.at.time)
            is DeliveryStatus.Read -> put("kind", "read").put("who", status.by).put("at", status.at.time)
            is DeliveryStatus.Failed -> put("kind", "failed").put("reason", status.reason)
        }
    }

    private fun deliveryStatus(json: JSONObject): DeliveryStatus = when (json.getString("kind")) {
        "under_way" -> DeliveryStatus.Sending
        "sent" -> DeliveryStatus.Sent
        "delivered" -> DeliveryStatus.Delivered(json.getString("who"), Date(json.getLong("at")))
        "read" -> DeliveryStatus.Read(json.getString("who"), Date(json.getLong("at")))
        else -> DeliveryStatus.Failed(json.optString("reason"))
    }

    private fun JSONObject.stringOrNull(key: String): String? = if (has(key)) getString(key) else null

    private fun JSONArray.strings(): List<String> = List(length(), ::getString)
}

/** By what a public message is recognised when it arrives again, possibly under another ID. */
internal object PublicMessageKeys {
    /** Tells a digest from an ID, which may be a hash as well. */
    private const val DIGEST_PREFIX = "#"

    fun isDigest(key: String): Boolean = key.startsWith(DIGEST_PREFIX)

    private val RECORDING = Regex("^(?:voice|video)_(?:live_)?([0-9a-fA-F]{16})(?:[_.]| \\(\\d+\\)).*")

    fun of(message: BitchatMessage): Set<String> =
        setOfNotNull(message.id, content(message), recording(message))

    /**
     * Radio copies of one message may carry different IDs. Bridged ones are told apart by the ID of
     * their event alone. A digest, so that what was deleted is not kept in another place.
     */
    fun content(message: BitchatMessage): String? {
        if (message.isBridged) return null
        return digest(
            message.senderPeerID ?: message.sender,
            message.timestamp.time.toString(),
            message.type.name,
            message.channel ?: "",
            message.content
        )
    }

    /** What the live stream of a person and the finished recording they send after it have in common. */
    fun recording(message: BitchatMessage): String? {
        if (message.type != BitchatMessageType.Audio && message.type != BitchatMessageType.Video) return null
        val sender = message.senderPeerID ?: return null
        val streamID = RECORDING.matchEntire(File(message.content).name)?.groupValues?.get(1) ?: return null
        return recording(sender, message.type, streamID)
    }

    fun recording(senderPeerID: String, type: BitchatMessageType, streamID: String): String =
        digest("recording", senderPeerID.lowercase(), type.name, streamID.lowercase())

    /** Whether the file was put together here from live packets, and so may have gaps. */
    fun isReconstructed(message: BitchatMessage): Boolean {
        val sender = message.senderPeerID ?: return false
        return recording(message) != null &&
            File(message.content).name.contains("_${sender}_mesh", ignoreCase = true)
    }

    private fun digest(vararg parts: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(parts.joinToString("\u001F").toByteArray(Charsets.UTF_8))
            .joinToString("", prefix = DIGEST_PREFIX) { "%02x".format(it) }
}
