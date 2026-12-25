package com.bitchat.android.board

import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

internal const val NOW_MS = 1_700_000_000_000L
internal const val HOUR_MS = 60 * 60 * 1000L
internal const val DAY_MS = 24 * HOUR_MS

/** Someone with a synthetic signing key. */
internal class TestAuthor(seed: Int) {
    private val privateKey = Ed25519PrivateKeyParameters(ByteArray(32) { seed.toByte() }, 0)
    val publicKey: ByteArray = privateKey.generatePublicKey().encoded

    fun sign(message: ByteArray): ByteArray = Ed25519Signer().run {
        init(true, privateKey)
        update(message, 0, message.size)
        generateSignature()
    }

    fun post(
        id: Int,
        content: String = "Notice $id",
        createdAtMs: Long = NOW_MS,
        expiresAtMs: Long = createdAtMs + DAY_MS,
        geohash: String = "",
        flags: Byte = 0
    ): BoardPost {
        val signature = sign(
            BoardPost.signingBytes(
                postID(id), geohash, content, publicKey, "tester",
                createdAtMs.toULong(), expiresAtMs.toULong(), flags
            )
        )
        return BoardPost(
            postID(id), geohash, content, publicKey, "tester",
            createdAtMs.toULong(), expiresAtMs.toULong(), flags, signature
        )
    }

    fun tombstone(id: Int, deletedAtMs: Long = NOW_MS): BoardTombstone = BoardTombstone(
        postID(id), publicKey, deletedAtMs.toULong(),
        sign(BoardTombstone.signingBytes(postID(id), deletedAtMs.toULong()))
    )
}

internal fun postID(id: Int): ByteArray =
    ByteArray(BoardWire.POST_ID_LENGTH).also { it[0] = (id shr 8).toByte(); it[1] = id.toByte() }

internal fun BoardWire.toPacket(timestampMs: Long = NOW_MS): BitchatPacket = BitchatPacket(
    type = MessageType.BOARD_POST.value,
    senderID = ByteArray(8) { 0x22 },
    timestamp = timestampMs.toULong(),
    payload = encode(),
    signature = ByteArray(64) { 0x33 },
    ttl = 7u
)
