package com.bitchat.android.ui

import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineDraftsTest {
    private val drafts = TimelineDrafts()

    @Test
    fun `each public chat keeps its own text`() {
        drafts["timeline:mesh"] = TextFieldValue("for everyone nearby")

        assertEquals("", drafts["timeline:geo:s00"].text)

        drafts["timeline:geo:s00"] = TextFieldValue("for the channel")

        assertEquals("for everyone nearby", drafts["timeline:mesh"].text)
        assertEquals("for the channel", drafts["timeline:geo:s00"].text)
    }

    @Test
    fun `sending in one chat leaves the others alone`() {
        drafts["timeline:mesh"] = TextFieldValue("sent")
        drafts["timeline:channel:#synthetic"] = TextFieldValue("still typing")

        drafts["timeline:mesh"] = TextFieldValue("")

        assertEquals("", drafts["timeline:mesh"].text)
        assertEquals("still typing", drafts["timeline:channel:#synthetic"].text)
    }

    @Test
    fun `clearing removes all of them`() {
        drafts["timeline:mesh"] = TextFieldValue("one")
        drafts["timeline:geo:s00"] = TextFieldValue("two")

        drafts.clear()

        assertEquals("", drafts["timeline:mesh"].text)
        assertEquals("", drafts["timeline:geo:s00"].text)
    }

    @Test
    fun `text and cursor survive the screen being made again`() {
        drafts["timeline:mesh"] = TextFieldValue("half a thought", TextRange(4))
        drafts["timeline:geo:s00"] = TextFieldValue("another", TextRange(0, 7))

        val restored = with(TimelineDrafts.Saver) {
            restore(SaverScope { true }.save(drafts)!!)!!
        }

        assertEquals(TextFieldValue("half a thought", TextRange(4)), restored["timeline:mesh"])
        assertEquals(TextFieldValue("another", TextRange(0, 7)), restored["timeline:geo:s00"])
    }

    @Test
    fun `only the latest are kept`() {
        repeat(TimelineDrafts.MAX_DRAFTS) { drafts["chat $it"] = TextFieldValue("text $it") }
        drafts["chat 0"] = TextFieldValue("edited again")

        drafts["one more"] = TextFieldValue("new")

        assertEquals("edited again", drafts["chat 0"].text)
        assertEquals("", drafts["chat 1"].text)
        assertEquals("text 2", drafts["chat 2"].text)
        assertEquals("new", drafts["one more"].text)
    }
}
