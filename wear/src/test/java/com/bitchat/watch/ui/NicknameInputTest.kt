package com.bitchat.watch.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Test

class NicknameInputTest {
    private fun edit(text: String, cursor: Int = text.length) =
        limitNickname(TextFieldValue(text, TextRange(cursor)))

    @Test
    fun `a nickname stops at twenty four characters`() {
        assertEquals("a".repeat(24), edit("a".repeat(30)).text)
    }
}
