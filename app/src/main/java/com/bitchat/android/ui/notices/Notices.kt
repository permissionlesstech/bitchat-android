package com.bitchat.android.ui.notices

import com.bitchat.android.board.BoardPost
import com.bitchat.android.board.BoardStore
import com.bitchat.android.util.toHexString

/** A notice from the mesh board, ready to be shown. */
data class Notice(
    val post: BoardPost,
    val isOwn: Boolean,
    /** From someone else, and the notices page has not been open since it arrived. */
    val isNew: Boolean,
    /** Fingerprint of whoever wrote it. Null for a stranger, who can only be hidden, not blocked. */
    val authorFingerprint: String?
) {
    val id: String = noticeID(post)

    /** On one line, for where there is no room for more. */
    val summary: String get() = post.content.replace(WHITESPACE, " ")

    val createdAtSeconds: Long get() = post.createdAtMs.toLong() / 1000
    val expiresAtSeconds: Long get() = post.expiresAtMs.toLong() / 1000

    private companion object {
        val WHITESPACE = Regex("\\s+")
    }
}

/** The notices to show: urgent ones first, then the newest. */
data class NoticesState(val notices: List<Notice> = emptyList()) {
    val new: List<Notice> = notices.filter { it.isNew }

    /** How many are from other people. */
    val othersCount: Int = notices.count { !it.isOwn }

    /** We have as many as one person can have, so posting another removes our oldest. */
    val isOwnLimitReached: Boolean = notices.count { it.isOwn } >= BoardStore.MAX_POSTS_PER_AUTHOR
}

/** Includes the author: post IDs are not secret, and anyone else could use the same one. */
internal fun noticeID(post: BoardPost): String =
    post.postID.toHexString() + post.authorSigningKey.toHexString()

/** What is on the mesh board at [nowMs] for this person. Leaves out what they hid or blocked. */
internal fun organizeNotices(
    posts: List<BoardPost>,
    nowMs: Long,
    memory: NoticeMemory.Contents,
    isOwn: (BoardPost) -> Boolean,
    fingerprintOf: (BoardPost) -> String?,
    isBlocked: (fingerprint: String) -> Boolean
): NoticesState = NoticesState(
    posts.asSequence()
        .filter { it.isLiveOnMeshBoard(nowMs) }
        .map { post ->
            val id = noticeID(post)
            val own = isOwn(post)
            Notice(
                post = post,
                isOwn = own,
                isNew = !own && id !in memory.seen,
                authorFingerprint = if (own) null else fingerprintOf(post)
            )
        }
        .filterNot { it.id in memory.hidden || it.authorFingerprint?.let(isBlocked) == true }
        .sortedWith(
            compareByDescending<Notice> { it.post.isUrgent }
                .thenByDescending { it.post.createdAtMs }
                .thenBy { it.id }
        )
        .toList()
)

internal fun BoardPost.isLiveOnMeshBoard(nowMs: Long): Boolean =
    isOnMeshBoard && expiresAtMs.toLong() > nowMs
