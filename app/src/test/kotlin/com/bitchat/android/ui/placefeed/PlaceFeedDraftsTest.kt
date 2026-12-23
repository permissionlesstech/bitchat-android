package com.bitchat.android.ui.placefeed

import com.bitchat.android.nostr.placefeed.PlaceFeedPreferences
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.nostr.placefeed.PostExpiry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

class PlaceFeedDraftsTest {
    private val s0 = PlaceFeedTarget("s0", isTeleported = true)
    private val s1 = PlaceFeedTarget("s1", isTeleported = true)

    @Before
    fun setUp() = reset()

    @After
    fun tearDown() = reset()

    private fun reset() {
        PlaceFeedDraftStore.clear()
        PlaceFeedPreferences.setDefaultExpiry(PostExpiry.PERMANENT)
    }

    @Test
    fun `coming back to a place finds its post and replies as they were`() {
        PlaceFeedDraftStore.of(s0).feed.text = "red scarf"
        PlaceFeedDraftStore.of(s0).thread("ABCD").text = "any news?"

        assertEquals("", PlaceFeedDraftStore.of(s1).feed.text)
        assertEquals("red scarf", PlaceFeedDraftStore.of(s0.copy(locationName = "Synthetic Bay")).feed.text)
        assertEquals("any news?", PlaceFeedDraftStore.of(s0).thread("abcd").text)
    }

    @Test
    fun `the live place keeps its draft from one cell to the next`() {
        PlaceFeedDraftStore.of(PlaceFeedTarget("s0000", isLiveDerived = true)).feed.text = "red scarf"

        val nextCell = PlaceFeedDraftStore.of(PlaceFeedTarget("s0001", isLiveDerived = true))
        assertEquals("red scarf", nextCell.feed.text)
        // The same cell picked by hand is a place of its own.
        assertEquals("", PlaceFeedDraftStore.of(PlaceFeedTarget("s0000")).feed.text)
    }

    @Test
    fun `new defaults reach untouched drafts only`() {
        PlaceFeedDraftStore.of(s0).feed.text = "red scarf"
        PlaceFeedDraftStore.of(s1)
        PlaceFeedPreferences.setDefaultExpiry(PostExpiry.HOURS_1)

        assertEquals(PostExpiry.PERMANENT, PlaceFeedDraftStore.of(s0).feed.expiry)
        assertEquals(PostExpiry.HOURS_1, PlaceFeedDraftStore.of(s1).feed.expiry)
    }

    @Test
    fun `a wipe also empties the drafts still on screen`() {
        val shown = PlaceFeedDraftStore.of(s0)
        shown.feed.text = "red scarf"
        val reply = shown.thread("abcd").apply { text = "any news?" }

        PlaceFeedDraftStore.clear()

        assertEquals("", shown.feed.text)
        assertEquals("", reply.text)
        assertNotSame(shown, PlaceFeedDraftStore.of(s0))
    }

    @Test
    fun `the oldest reply drafts make room for new ones`() {
        val drafts = PlaceFeedDraftStore.of(s0)
        val kept = drafts.thread("kept").apply { text = "kept" }
        drafts.thread("oldest").text = "oldest"
        repeat(PlaceFeedDrafts.MAX_THREAD_DRAFTS - 1) {
            drafts.thread("kept")
            drafts.thread("thread$it")
        }

        assertSame(kept, drafts.thread("kept"))
        assertEquals("", drafts.thread("oldest").text)
    }
}
