package com.bitchat.android.services.routing

import android.util.Log
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.mesh.MeshService
import java.util.concurrent.ConcurrentHashMap

/**
 * Plans Noise handshakes for conversations with queued messages, with a growing delay between
 * attempts. Call it only while holding the router's monitor.
 */
internal class HandshakeRetries(private val cancellations: DispatchCancellations) {
    private data class ConversationRetry(
        val handshakeAttempts: Int,
        val nextHandshakeAttemptAtMs: Long
    )

    private val retryState = ConcurrentHashMap<String, ConversationRetry>()

    /**
     * Schedule a Noise handshake initiation for a conversation with queued messages, applying
     * exponential backoff between attempts. [immediate] resets the backoff (peer just
     * appeared or a new message was queued). Kicks are suppressed while a previous
     * attempt is still inside its backoff window, so alias duplicates and frequent
     * peer-list updates cannot spam handshakes.
     */
    fun kickHandshakeLocked(
        conversationID: String,
        meshTarget: String,
        service: MeshService,
        immediate: Boolean,
        nowMs: Long,
        effects: MutableList<RouterSideEffect>
    ) {
        val current = retryState[conversationID]
        if (current != null && nowMs < current.nextHandshakeAttemptAtMs) return
        val attempts = if (immediate) 0 else (current?.handshakeAttempts ?: 0)
        val backoff = OutboxRetryPolicy.handshakeRetryBackoffMs(attempts)
        retryState[conversationID] = ConversationRetry(
            handshakeAttempts = attempts + 1,
            nextHandshakeAttemptAtMs = nowMs + backoff
        )
        effects.add(
            RouterSideEffect.KickHandshake(
                service = service,
                meshTarget = meshTarget,
                guard = cancellations.captureDispatchGuardLocked(conversationID, meshTarget)
            )
        )
        Log.d(TAG, "Handshake attempt ${attempts + 1} for ${conversationID.take(16)}…, next retry in ${backoff}ms")
    }

    /** Reset handshake backoff for a conversation whose session just came up. */
    fun resetRetryLocked(peerID: String) {
        retryState.remove(ContactDirectory.canonicalConversationId(peerID))
        retryState.remove(peerID)
    }

    fun removeLocked(conversationID: String) {
        retryState.remove(conversationID)
    }

    fun removeAllLocked(matches: (String) -> Boolean) {
        for (retryKey in retryState.keys.toList()) {
            if (matches(retryKey)) {
                retryState.remove(retryKey)
            }
        }
    }

    fun clearLocked() {
        retryState.clear()
    }

    private companion object {
        const val TAG = "MessageRouter"
    }
}
