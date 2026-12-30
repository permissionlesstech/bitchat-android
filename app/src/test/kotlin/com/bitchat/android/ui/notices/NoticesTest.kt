package com.bitchat.android.ui.notices

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticesTest {
    private val me = 1

    private fun organize(
        vararg posts: com.bitchat.android.board.BoardPost,
        memory: NoticeMemory.Contents = NoticeMemory.Contents(),
        blocked: Set<String> = emptySet()
    ) = organizeNotices(
        posts = posts.toList(),
        nowMs = NOW_MS,
        memory = memory,
        isOwn = { it.isBy(signingKey(me)) },
        fingerprintOf = { fingerprint(it.authorSigningKey[0].toInt()) },
        isBlocked = { it in blocked }
    )

    private fun NoticesState.contents() = notices.map { it.post.content }

    @Test
    fun `urgent notices come first, then the newest`() {
        val state = organize(
            post(1, createdAtMs = NOW_MS - 3 * HOUR_MS),
            post(2, createdAtMs = NOW_MS - HOUR_MS),
            post(3, createdAtMs = NOW_MS - 5 * HOUR_MS, isUrgent = true)
        )

        assertEquals(listOf("Notice 3", "Notice 2", "Notice 1"), state.contents())
        assertEquals("Notice 3", state.new.first().post.content)
    }

    @Test
    fun `expired notices and those for a place are left out`() {
        val state = organize(post(1, expiresAtMs = NOW_MS), post(2, geohash = "s0"), post(3))

        assertEquals(listOf("Notice 3"), state.contents())
    }

    @Test
    fun `a notice is new until it was seen, our own never is`() {
        val seen = post(1)
        val state = organize(
            seen, post(2), post(3, author = me),
            memory = NoticeMemory.Contents(seen = mapOf(noticeID(seen) to NOW_MS + HOUR_MS))
        )

        assertEquals(listOf("Notice 2"), state.new.map { it.post.content })
        assertEquals(3, state.notices.size)
        assertEquals(2, state.othersCount)
    }

    @Test
    fun `what was hidden, or comes from someone blocked, is not shown`() {
        val hidden = post(1)
        val state = organize(
            hidden, post(2, author = 3), post(3),
            memory = NoticeMemory.Contents(hidden = mapOf(noticeID(hidden) to NOW_MS + HOUR_MS)),
            blocked = setOf(fingerprint(3))
        )

        assertEquals(listOf("Notice 3"), state.contents())
    }

    @Test
    fun `the limit is reached with five of our own`() {
        val four = Array(4) { post(it, author = me) }

        assertFalse(organize(*four, post(9)).isOwnLimitReached)
        assertTrue(organize(*four, post(9, author = me)).isOwnLimitReached)
    }

    @Test
    fun `the same post ID from someone else is another notice`() {
        assertNotEquals(noticeID(post(1, author = 2)), noticeID(post(1, author = 3)))
    }

    @Test
    fun `the summary is a single line`() {
        assertEquals("Water at gate 3", notice(post(1, content = "Water\n\nat  gate 3")).summary)
    }
}
