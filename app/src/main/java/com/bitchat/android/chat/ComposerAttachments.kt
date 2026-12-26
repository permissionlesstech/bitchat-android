package com.bitchat.android.chat

import androidx.compose.runtime.Immutable
import com.bitchat.android.conversations.ContactDirectory
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

enum class AttachmentKind { Photo, Video, File }

/** A photo, video or file chosen for a chat but not sent yet. [path] is the app's own copy of it. */
@Immutable
data class ComposerAttachment(val path: String, val kind: AttachmentKind)

/**
 * What waits to be sent in each chat, one photo, video or file per chat. Like a draft it stays with the
 * chat it was chosen in, whichever chat is open by the time it is ready.
 */
class ComposerAttachments {
    private val _waiting = MutableStateFlow<Map<String, ComposerAttachment>>(emptyMap())
    val waiting: StateFlow<Map<String, ComposerAttachment>> = _waiting.asStateFlow()

    /** Puts [attachment] in the chat, in place of the one already there. */
    fun put(chat: String, attachment: ComposerAttachment) {
        _waiting.getAndUpdate { it + (chat to attachment) }[chat]
            ?.takeIf { it.path != attachment.path }
            ?.delete()
    }

    /** Hands the attachment over to be sent. */
    fun take(chat: String): ComposerAttachment? = _waiting.getAndUpdate { it - chat }[chat]

    /** Returns an attachment that could not be sent, unless another one has taken its place. */
    fun putBack(chat: String, attachment: ComposerAttachment) {
        val inPlace = _waiting.getAndUpdate { if (chat in it) it else it + (chat to attachment) }[chat]
        if (inPlace != null && inPlace.path != attachment.path) attachment.delete()
    }

    fun discard(chat: String) {
        take(chat)?.delete()
    }

    fun clear() {
        _waiting.getAndUpdate { emptyMap() }.values.forEach { it.delete() }
    }

    private fun ComposerAttachment.delete() {
        runCatching { File(path).delete() }
    }
}

/** Names the chat with [peerID], a person or a group, or else the public [channel] or `#mesh`. */
fun attachmentChat(peerID: String?, channel: String?): String = when {
    peerID != null -> "private:" + ContactDirectory.canonicalConversationId(peerID).lowercase()
    channel != null -> "channel:$channel"
    else -> "mesh"
}
