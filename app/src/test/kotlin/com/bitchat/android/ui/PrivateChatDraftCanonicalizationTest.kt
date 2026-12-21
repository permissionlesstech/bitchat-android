package com.bitchat.android.ui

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
}
