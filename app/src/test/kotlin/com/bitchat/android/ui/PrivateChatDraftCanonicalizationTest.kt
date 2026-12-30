package com.bitchat.android.ui

import com.bitchat.android.ui.chat.PrivateDraftField
import com.bitchat.android.ui.chat.resolvePrivateChatDraftOnPeerChange
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Test

class PrivateChatDraftCanonicalizationTest {

    @Test
    fun `canonicalizing peer ID to same conversation preserves in-progress draft and cursor`() {
        val current = TextFieldValue(text = "hello world", selection = TextRange(5))
        val aliases = mapOf(
            "deadbeef00000001" to "canonical-noise-key-1",
            "canonical-noise-key-1" to "canonical-noise-key-1"
        )

        val resolved = resolvePrivateChatDraftOnPeerChange(
            previousPeerID = "deadbeef00000001",
            newPeerID = "canonical-noise-key-1",
            currentValue = current,
            canonicalize = { aliases[it] ?: it },
            loadDraft = { "stale-persisted-draft" }
        )

        assertEquals(current, resolved)
    }

    @Test
    fun `switching to a different conversation loads that conversation draft with cursor at end`() {
        val current = TextFieldValue(text = "draft for alice", selection = TextRange(3))
        val resolved = resolvePrivateChatDraftOnPeerChange(
            previousPeerID = "alice-id",
            newPeerID = "bob-id",
            currentValue = current,
            canonicalize = { it },
            loadDraft = { id -> if (id == "bob-id") "draft for bob" else "" }
        )

        assertEquals(
            TextFieldValue(text = "draft for bob", selection = TextRange("draft for bob".length)),
            resolved
        )
    }

    private val stored = mutableMapOf<String, String>()
    private val field = PrivateDraftField(
        peerID = "alice-id",
        load = { stored[it].orEmpty() },
        save = { id, text -> if (text.isBlank()) stored.remove(id) else stored[id] = text },
        canonicalize = { it }
    )

    @Test
    fun `a reply that failed outside shows below what is typed in the open chat`() {
        field.edit(TextFieldValue("half a thought ", TextRange(4)))

        stored["alice-id"] = "half a thought\non my way"
        field.refresh()

        assertEquals("half a thought\non my way", field.value.text)
    }

    @Test
    fun `a reply that failed outside shows in an empty field`() {
        field.edit(TextFieldValue(" "))

        stored["alice-id"] = "on my way"
        field.refresh()

        assertEquals("on my way", field.value.text)
    }

    @Test
    fun `a draft that only follows the typing leaves the field alone`() {
        val typed = TextFieldValue("half a thought ", TextRange(4))
        field.edit(typed)

        field.refresh()
        assertEquals(typed, field.value)

        stored.clear()
        field.refresh()
        assertEquals(typed, field.value)
    }

    @Test
    fun `sending empties the field and the draft at once`() {
        field.edit(TextFieldValue("hello"))

        assertEquals("hello", field.take())
        assertEquals("", field.take())
        assertEquals(emptyMap<String, String>(), stored)
    }

    @Test
    fun `text that was refused returns above what was typed since, also before the field hears of it`() {
        field.edit(TextFieldValue("refused"))
        field.take()
        field.edit(TextFieldValue("next", TextRange(2)))

        stored["alice-id"] = "refused\nnext"
        field.edit(TextFieldValue("next!", TextRange(5)))

        assertEquals(TextFieldValue("refused\nnext!", TextRange(13)), field.value)
        assertEquals("refused\nnext!", stored["alice-id"])
    }

    @Test
    fun `text that was refused after leaving the chat waits in its draft`() {
        field.edit(TextFieldValue("refused"))
        field.take()
        field.show("bob-id")

        stored["alice-id"] = "refused"
        field.refresh()
        assertEquals("", field.value.text)

        field.show("alice-id")
        assertEquals("refused", field.value.text)
    }
}
