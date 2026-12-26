package com.bitchat.android.ui

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** TalkBack reads the row's description, so every language needs words for its two state glyphs. */
class ConversationRowStateTest {
    @Test
    fun `every language that names muted also names pinned`() {
        File("src/main/res").listFiles().orEmpty()
            .map { File(it, "strings.xml") }
            .filter { it.isFile && "name=\"person_muted\"" in it.readText() }
            .forEach { strings ->
                assertTrue(strings.path, "name=\"conversation_pinned\"" in strings.readText())
            }
    }
}
