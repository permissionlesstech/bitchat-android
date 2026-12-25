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

    @Test
    fun `a space can be typed between two words`() {
        assertEquals("Alex ", edit("Alex ").text)
        assertEquals("Alex Smith", edit("Alex Smith").text)
    }

    @Test
    fun `editing in the middle leaves the cursor there`() {
        assertEquals(TextRange(2), edit("Al ex", cursor = 2).selection)
    }

    @Test
    fun `cutting a long name keeps the cursor inside it`() {
        assertEquals(TextRange(3), edit("a".repeat(30), cursor = 3).selection)
        assertEquals(TextRange(24), edit("a".repeat(30)).selection)
    }
}
