package com.bitchat.android.ui.reactions.emoji

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EmojiPickerHistoryRobolectricTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val history = EmojiPickerHistory.from(context)
    private val thumbs = EmojiChoice("👍", listOf("👍", "👍🏻", "👍🏽"))

    @Test
    fun `recently used is newest first, without repeats, and bounded`() {
        (1..20).forEach { history.recordUse("e$it", null) }
        history.recordUse("e5", null)

        val recent = history.recent()
        assertEquals(EmojiPickerHistory.MAX_RECENT, recent.size)
        assertEquals(listOf("e5", "e20", "e19"), recent.take(3))
    }

    @Test
    fun `the skin tone picked last is the one shown, until the default is picked again`() {
        history.recordUse("👍🏽", thumbs)
        assertEquals("👍🏽", history.preferredForm(thumbs))

        history.recordUse("👍", thumbs)
        assertEquals("👍", history.preferredForm(thumbs))
    }

    @Test
    fun `a panic wipe forgets everything`() {
        history.recordUse("👍🏽", thumbs)

        assertTrue(clearEmojiPickerHistory(context))

        assertEquals(emptyList<String>(), EmojiPickerHistory.from(context).recent())
        assertEquals("👍", EmojiPickerHistory.from(context).preferredForm(thumbs))
    }
}
