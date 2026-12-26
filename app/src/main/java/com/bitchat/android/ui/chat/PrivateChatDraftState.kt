package com.bitchat.android.ui.chat

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.bitchat.android.chat.withTextBefore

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

/**
 * The message field of an open private chat.
 *
 * The draft belongs to `ConversationListPreferences`, which outlives the screen. Others write to it
 * too: a message that could not be sent returns there, and so does a reply from a notification. The
 * field shows such text along with what is typed, and never writes over it. Main thread only.
 */
@Stable
internal class PrivateDraftField(
    peerID: String,
    private val load: (String) -> String,
    private val save: (String, String) -> Unit,
    private val canonicalize: (String) -> String
) {
    private var peerID = peerID

    /** The stored draft that [value] is based on. */
    private var known = load(peerID)

    var value by mutableStateOf(TextFieldValue(known, TextRange(known.length)))
        private set

    /** Follows the chat to another ID of the same person, or shows the draft of another chat. */
    fun show(newPeerID: String) {
        refresh()
        value = resolvePrivateChatDraftOnPeerChange(peerID, newPeerID, value, canonicalize, load)
        peerID = newPeerID
        known = load(newPeerID)
    }

    fun edit(typed: TextFieldValue) {
        value = draftWithChanges(typed, known, load(peerID))
        // Set before too, as saving can bring on a refresh. The store may keep less than this.
        known = value.text
        save(peerID, value.text)
        known = load(peerID)
    }

    /** Takes over what others stored since. */
    fun refresh() {
        val stored = load(peerID)
        value = draftWithChanges(value, known, stored)
        known = stored
    }

    /** Empties the field for a message on its way out and returns what was typed. */
    fun take(): String {
        refresh()
        return value.text.also { edit(TextFieldValue("")) }
    }
}

/**
 * What the field shows for [typed], which was based on the stored draft [before], now that the
 * stored one is [after]. Text can only have been added above or below; a draft that is gone or
 * replaced says nothing about what is in the field.
 */
internal fun draftWithChanges(typed: TextFieldValue, before: String, after: String): TextFieldValue {
    if (before == after || after.isBlank()) return typed
    val base = before.trimEnd()
    return when {
        typed.text.isBlank() && base.isEmpty() -> TextFieldValue(after, TextRange(after.length))
        base.isEmpty() -> typed.withTextBefore(after)
        after.startsWith("$base\n") -> {
            val text = typed.text.trimEnd() + after.removePrefix(base)
            TextFieldValue(text, TextRange(text.length))
        }
        after.endsWith("\n$before") -> typed.withTextBefore(after.removeSuffix("\n$before"))
        else -> typed
    }
}
