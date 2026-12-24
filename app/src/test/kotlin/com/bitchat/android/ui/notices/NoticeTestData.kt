package com.bitchat.android.ui.notices

import com.bitchat.android.board.BoardPost
import com.bitchat.android.board.BoardWire
import com.bitchat.android.identity.ContactIdentityResolver

internal const val NOW_MS = 1_700_000_000_000L
internal const val HOUR_MS = 60 * 60 * 1000L

/** A synthetic signing key. Nothing here checks signatures. */
internal fun signingKey(seed: Int) = ByteArray(32) { seed.toByte() }

internal fun noiseKey(seed: Int) = ByteArray(32) { (0x40 + seed).toByte() }

internal fun fingerprint(seed: Int): String = ContactIdentityResolver.fingerprintHex(noiseKey(seed))

internal fun post(
    id: Int,
    author: Int = 2,
    content: String = "Notice $id",
    createdAtMs: Long = NOW_MS,
    expiresAtMs: Long = NOW_MS + 24 * HOUR_MS,
    geohash: String = "",
    isUrgent: Boolean = false,
    nickname: String = "alice"
) = BoardPost(
    ByteArray(BoardWire.POST_ID_LENGTH) { id.toByte() }, geohash, content, signingKey(author), nickname,
    createdAtMs.toULong(), expiresAtMs.toULong(), (if (isUrgent) 1 else 0).toByte(), ByteArray(64) { id.toByte() }
)

internal fun notice(
    post: BoardPost,
    isOwn: Boolean = false,
    isNew: Boolean = true,
    authorFingerprint: String? = null
) = Notice(post, isOwn, isNew, authorFingerprint)

/** [NoticeMemory] on a "disk" that a second one can be opened on. */
internal class TestDisk(var saved: String? = null, var nowMs: Long = NOW_MS) {
    var writes = 0
    fun open() = NoticeMemory({ saved }, { saved = it; writes++ }, { nowMs })
}
