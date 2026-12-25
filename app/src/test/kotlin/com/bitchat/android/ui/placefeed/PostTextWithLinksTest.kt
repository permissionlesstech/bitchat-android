package com.bitchat.android.ui.placefeed

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PostTextWithLinksTest {
    private val isolates = Regex("[\\u2066\\u2069]")

    private fun open(content: String): List<String> {
        val opened = mutableListOf<String>()
        val text = postTextWithLinks(content, Color.Blue, opened::add)
        assertEquals(content, text.text.replace(isolates, ""))
        text.getLinkAnnotations(0, text.length).forEach {
            (it.item as LinkAnnotation.Clickable).run { linkInteractionListener!!.onClick(this) }
        }
        return opened
    }

    @Test
    fun `every address opens, without the punctuation of the sentence around it`() {
        assertEquals(
            listOf("https://ferry.example.com/today", "https://example.org/map"),
            open("Times are on https://ferry.example.com/today, map: (https://example.org/map).")
        )
    }

    @Test
    fun `text without an address stays plain`() {
        assertTrue(open("The ferry leaves at nine. Bring a coat.").isEmpty())
        assertTrue(open("").isEmpty())
    }
}
