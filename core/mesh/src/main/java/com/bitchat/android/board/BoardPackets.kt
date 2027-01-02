package com.bitchat.android.board

import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

/**
 * Payload of a `BOARD_POST` (`0x23`) packet: a signed notice, or the signed deletion of one.
 *
 * Same format as iOS `BoardPackets.swift`. A list of TLVs with a one-byte type and a two-byte
 * big-endian length; unknown types are skipped:
 * - 0x01 kind (1 byte): 1 = post, 2 = tombstone
 * - 0x02 post ID (16 random bytes)
 * - 0x03 geohash (UTF-8, up to 12 characters; empty = the mesh board) [post]
 * - 0x04 content (UTF-8, 1 to 512 bytes) [post]
 * - 0x05 author's Ed25519 public key (32 bytes)
 * - 0x06 author's nickname (UTF-8, up to 64 bytes) [post]
 * - 0x07 created at (u64, ms) [post]
 * - 0x08 expires at (u64, ms, up to 7 days after 0x07) [post]
 * - 0x09 flags (1 byte): bit 0 = urgent [post]
 * - 0x0A Ed25519 signature (64 bytes)
 * - 0x0B deleted at (u64, ms) [tombstone]
 *
 * The author signs the payload itself, so anyone can check a notice after its author has left.
 */
sealed class BoardWire(
    val postID: ByteArray,
    val authorSigningKey: ByteArray,
    val signature: ByteArray
) {
    /** The bytes the author signs. Fields of variable length carry their length. */
    abstract fun signingBytes(): ByteArray

    abstract fun encode(): ByteArray

    fun hasValidSignature(): Boolean = try {
        val message = signingBytes()
        Ed25519Signer().run {
            init(false, Ed25519PublicKeyParameters(authorSigningKey, 0))
            update(message, 0, message.size)
            verifySignature(signature)
        }
    } catch (_: RuntimeException) {
        false
    }

    fun isBy(signingKey: ByteArray): Boolean = authorSigningKey.contentEquals(signingKey)

    // The signature covers every field.
    override fun equals(other: Any?): Boolean =
        other is BoardWire && other.javaClass == javaClass &&
            signature.contentEquals(other.signature) &&
            authorSigningKey.contentEquals(other.authorSigningKey) &&
            signingBytes().contentEquals(other.signingBytes())

    override fun hashCode(): Int = signature.contentHashCode()

    companion object {
        const val POST_ID_LENGTH = 16
        const val MAX_CONTENT_BYTES = 512
        const val MAX_NICKNAME_BYTES = 64
        const val MAX_LIFETIME_MS: Long = 7 * 24 * 60 * 60 * 1000L
        /** Android ceiling covering a max post (748 B) plus [MAX_UNKNOWN_TLV_BYTES] and 2 B remainder. */
        internal const val MAX_PAYLOAD_BYTES = 1024
        /** Total unknown TLV bytes allowed per payload, including each 3-byte TLV header. */
        internal const val MAX_UNKNOWN_TLV_BYTES = 256
        internal const val SIGNING_KEY_LENGTH = 32
        internal const val SIGNATURE_LENGTH = 64
        internal const val MAX_GEOHASH_LENGTH = 12
        internal const val GEOHASH_ALPHABET = "0123456789bcdefghjkmnpqrstuvwxyz"

        internal const val KIND_POST: Byte = 0x01
        internal const val KIND_TOMBSTONE: Byte = 0x02

        internal const val KIND = 0x01
        internal const val POST_ID = 0x02
        internal const val GEOHASH = 0x03
        internal const val CONTENT = 0x04
        internal const val AUTHOR_KEY = 0x05
        internal const val NICKNAME = 0x06
        internal const val CREATED_AT = 0x07
        internal const val EXPIRES_AT = 0x08
        internal const val FLAGS = 0x09
        internal const val SIGNATURE = 0x0A
        internal const val DELETED_AT = 0x0B

        /** Checks the format only. Call [hasValidSignature] before trusting the result. */
        fun decode(payload: ByteArray): BoardWire? {
            val fields = readFields(payload) ?: return null
            val postID = fields[POST_ID] ?: return null
            val authorKey = fields[AUTHOR_KEY] ?: return null
            val signature = fields[SIGNATURE] ?: return null
            return when (fields[KIND]?.single()) {
                KIND_POST -> {
                    val geohash = fields[GEOHASH]?.toStrictUtf8() ?: return null
                    val content = fields[CONTENT]?.toStrictUtf8() ?: return null
                    val nickname = fields[NICKNAME]?.toStrictUtf8() ?: return null
                    val createdAt = fields[CREATED_AT]?.toULongOrNull() ?: return null
                    val expiresAt = fields[EXPIRES_AT]?.toULongOrNull() ?: return null
                    val flags = fields[FLAGS]?.single() ?: return null
                    if (content.isEmpty() || geohash.any { it !in GEOHASH_ALPHABET }) return null
                    if (expiresAt <= createdAt || expiresAt - createdAt > MAX_LIFETIME_MS.toULong()) return null
                    BoardPost(postID, geohash, content, authorKey, nickname, createdAt, expiresAt, flags, signature)
                }
                KIND_TOMBSTONE -> {
                    val deletedAt = fields[DELETED_AT]?.toULongOrNull() ?: return null
                    BoardTombstone(postID, authorKey, deletedAt, signature)
                }
                else -> null
            }
        }

        private fun readFields(payload: ByteArray): Map<Int, ByteArray>? {
            if (payload.size > MAX_PAYLOAD_BYTES) return null
            val fields = HashMap<Int, ByteArray>()
            var offset = 0
            var unknownBytes = 0
            // Like iOS, ignore a remainder that is too short to be a TLV header.
            while (offset + 3 <= payload.size) {
                val type = payload[offset].toInt() and 0xff
                val length = ((payload[offset + 1].toInt() and 0xff) shl 8) or
                    (payload[offset + 2].toInt() and 0xff)
                offset += 3
                if (offset + length > payload.size) return null
                val allowed = isAllowedKnownLength(type, length)
                if (allowed != null) {
                    if (!allowed || type in fields) return null
                    fields[type] = payload.copyOfRange(offset, offset + length)
                } else {
                    unknownBytes += 3 + length
                    if (unknownBytes > MAX_UNKNOWN_TLV_BYTES) return null
                }
                offset += length
            }
            return fields
        }

        private fun isAllowedKnownLength(type: Int, length: Int): Boolean? = when (type) {
            KIND, FLAGS -> length == 1
            POST_ID -> length == POST_ID_LENGTH
            GEOHASH -> length <= MAX_GEOHASH_LENGTH
            CONTENT -> length <= MAX_CONTENT_BYTES
            AUTHOR_KEY -> length == SIGNING_KEY_LENGTH
            NICKNAME -> length <= MAX_NICKNAME_BYTES
            CREATED_AT, EXPIRES_AT, DELETED_AT -> length == Long.SIZE_BYTES
            SIGNATURE -> length == SIGNATURE_LENGTH
            else -> null
        }

        private fun ByteArray.toStrictUtf8(): String? = try {
            decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            null
        }

        private fun ByteArray.toULongOrNull(): ULong? =
            if (size == Long.SIZE_BYTES) ByteBuffer.wrap(this).long.toULong() else null
    }
}

/** A notice. [geohash] is empty for the mesh board, the only board Android shows. */
class BoardPost(
    postID: ByteArray,
    val geohash: String,
    val content: String,
    authorSigningKey: ByteArray,
    val authorNickname: String,
    val createdAtMs: ULong,
    val expiresAtMs: ULong,
    val flags: Byte,
    signature: ByteArray
) : BoardWire(postID, authorSigningKey, signature) {
    val isUrgent: Boolean get() = flags.toInt() and FLAG_URGENT != 0
    val isOnMeshBoard: Boolean get() = geohash.isEmpty()

    override fun signingBytes(): ByteArray = signingBytes(
        postID, geohash, content, authorSigningKey, authorNickname, createdAtMs, expiresAtMs, flags
    )

    override fun encode(): ByteArray = buildBytes {
        writeTlv(KIND, byteArrayOf(KIND_POST))
        writeTlv(POST_ID, postID)
        writeTlv(GEOHASH, geohash.encodeToByteArray())
        writeTlv(CONTENT, content.encodeToByteArray())
        writeTlv(AUTHOR_KEY, authorSigningKey)
        writeTlv(NICKNAME, authorNickname.encodeToByteArray())
        writeTlv(CREATED_AT, createdAtMs.toBytes())
        writeTlv(EXPIRES_AT, expiresAtMs.toBytes())
        writeTlv(FLAGS, byteArrayOf(flags))
        writeTlv(SIGNATURE, signature)
    }

    companion object {
        const val FLAG_URGENT = 0x01
        private const val SIGNING_CONTEXT = "bitchat-board-v1"

        fun signingBytes(
            postID: ByteArray,
            geohash: String,
            content: String,
            authorSigningKey: ByteArray,
            authorNickname: String,
            createdAtMs: ULong,
            expiresAtMs: ULong,
            flags: Byte
        ): ByteArray = buildBytes {
            writeContext(SIGNING_CONTEXT)
            write(postID)
            writeWithLength(geohash.encodeToByteArray())
            writeWithLength(content.encodeToByteArray())
            write(authorSigningKey)
            writeWithLength(authorNickname.encodeToByteArray())
            write(createdAtMs.toBytes())
            write(expiresAtMs.toBytes())
            write(byteArrayOf(flags))
        }
    }
}

/** The deletion of a notice. Counts only if the notice has the same [authorSigningKey]. */
class BoardTombstone(
    postID: ByteArray,
    authorSigningKey: ByteArray,
    val deletedAtMs: ULong,
    signature: ByteArray
) : BoardWire(postID, authorSigningKey, signature) {

    override fun signingBytes(): ByteArray = signingBytes(postID, deletedAtMs)

    override fun encode(): ByteArray = buildBytes {
        writeTlv(KIND, byteArrayOf(KIND_TOMBSTONE))
        writeTlv(POST_ID, postID)
        writeTlv(AUTHOR_KEY, authorSigningKey)
        writeTlv(DELETED_AT, deletedAtMs.toBytes())
        writeTlv(SIGNATURE, signature)
    }

    companion object {
        private const val SIGNING_CONTEXT = "bitchat-board-del-v1"

        fun signingBytes(postID: ByteArray, deletedAtMs: ULong): ByteArray = buildBytes {
            writeContext(SIGNING_CONTEXT)
            write(postID)
            write(deletedAtMs.toBytes())
        }
    }
}

private fun buildBytes(write: DataOutputStream.() -> Unit): ByteArray =
    ByteArrayOutputStream().also { DataOutputStream(it).write() }.toByteArray()

private fun ULong.toBytes(): ByteArray = ByteBuffer.allocate(Long.SIZE_BYTES).putLong(toLong()).array()

private fun DataOutputStream.writeContext(context: String) {
    writeByte(context.length)
    write(context.encodeToByteArray())
}

private fun DataOutputStream.writeWithLength(value: ByteArray) {
    writeShort(value.size)
    write(value)
}

private fun DataOutputStream.writeTlv(type: Int, value: ByteArray) {
    writeByte(type)
    writeWithLength(value)
}
