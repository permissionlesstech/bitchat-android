package com.bitchat.android.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * Resolves the composer [TextFieldValue] when a private chat's active `peerID` changes.
 *
 * When a peer ID canonicalizes to the same conversation (e.g., transient BLE peerID ->
 * canonical Noise-key conversation ID), the in-progress draft text and cursor selection are
 * preserved intact. When switching to a genuinely different conversation, the stored draft for
 * the new conversation is loaded with the cursor at the end.
 */
internal fun resolvePrivateChatDraftOnPeerChange(
    previousPeerID: String?,
    newPeerID: String,
    currentValue: TextFieldValue,
    canonicalize: (String) -> String,
    loadDraft: (String) -> String
): TextFieldValue {
    if (previousPeerID != null &&
        canonicalize(previousPeerID).equals(canonicalize(newPeerID), ignoreCase = true)
    ) {
        return currentValue
    }
    val draft = loadDraft(newPeerID)
    return TextFieldValue(text = draft, selection = TextRange(draft.length))
}
