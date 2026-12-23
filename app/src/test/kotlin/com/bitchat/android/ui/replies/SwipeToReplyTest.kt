package com.bitchat.android.ui.replies

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeToReplyTest {

    @Test
    fun `a message follows the finger up to the threshold and resists beyond it`() {
        assertEquals(0f, replyPullOffset(-20f, threshold = 100f))
        assertEquals(60f, replyPullOffset(60f, threshold = 100f))
        assertEquals(100f, replyPullOffset(100f, threshold = 100f))
        val far = replyPullOffset(200f, threshold = 100f)
        assertTrue(far > 100f && far < 130f)
    }

    @Test
    fun `only a clearly sideways movement towards the reply starts a pull`() {
        assertTrue(startsReplyPull(Offset(-20f, 5f), towardsReply = -1f, touchSlop = 10f))
        assertFalse("not far enough", startsReplyPull(Offset(-8f, 0f), towardsReply = -1f, touchSlop = 10f))
        assertFalse("a scroll", startsReplyPull(Offset(-20f, 18f), towardsReply = -1f, touchSlop = 10f))
        assertFalse("the other way", startsReplyPull(Offset(20f, 0f), towardsReply = -1f, touchSlop = 10f))
        assertTrue("right to left", startsReplyPull(Offset(20f, 0f), towardsReply = 1f, touchSlop = 10f))
    }
}
