package com.bitchat.android.ui.replies

import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.model.ReplyTarget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The message each composer is replying to.
 *
 * Keyed by composer, because the private chat sheet keeps its own composer open over the
 * timeline's, and each conversation keeps its own reply until it is sent or cancelled.
 */
class ComposerReplies {
    private val _targets = MutableStateFlow<Map<String, ReplyTarget>>(emptyMap())
    val targets: StateFlow<Map<String, ReplyTarget>> = _targets.asStateFlow()

    fun set(composer: String, target: ReplyTarget) {
        _targets.update { it + (composer to target) }
    }

    fun cancel(composer: String) {
        _targets.update { it - composer }
    }

    /** Ends the reply once it is sent, unless another message was chosen meanwhile. */
    fun sent(composer: String, target: ReplyTarget) {
        _targets.update { if (it[composer] == target) it - composer else it }
    }

    fun clearAll() {
        _targets.value = emptyMap()
    }

    /**
     * What to send for [text] typed into [composer]: the text with the quote in front while a
     * reply is open. Commands are never quoted, as on iOS. [maxUtf8Bytes] limits a reply that has
     * to fit a fixed-size field.
     */
    fun payload(composer: String, text: String, maxUtf8Bytes: Int? = null): String {
        val target = _targets.value[composer] ?: return text
        if (text.startsWith("/")) return text
        return if (maxUtf8Bytes != null) MessageReplyCodec.encode(target, text, maxUtf8Bytes)
        else MessageReplyCodec.encode(target, text)
    }
}

/** The composer under a public timeline, named by the timeline's conversation key. */
fun timelineComposerKey(conversationKey: String): String = "timeline:$conversationKey"

/** The composer in the private chat sheet for [peerID], a person or a group. */
fun privateComposerKey(peerID: String): String = "private:$peerID"
