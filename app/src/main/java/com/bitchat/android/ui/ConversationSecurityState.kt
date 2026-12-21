package com.bitchat.android.ui

import androidx.annotation.StringRes
import com.bitchat.android.R

/**
 * Resolves the Noise session shown for a private conversation.
 *
 * Persistent conversations use a canonical contact ID, while live Noise sessions are keyed by
 * the currently connected mesh peer ID. Prefer that live identity and retain the conversation ID
 * as a fallback for peers whose IDs are already identical.
 */
internal fun resolveConversationSessionState(
    conversationID: String,
    activeMeshPeerID: String?,
    peerSessionStates: Map<String, String>
): String? {
    return activeMeshPeerID?.let(peerSessionStates::get)
        ?: peerSessionStates[conversationID]
}

/** How well a private conversation is protected, in words. */
@StringRes
internal fun conversationSecurityLabel(isVerified: Boolean, sessionState: String?): Int = when {
    isVerified -> R.string.fingerprint_status_verified
    sessionState == "established" -> R.string.fingerprint_status_encrypted
    sessionState == "handshaking" -> R.string.fingerprint_status_handshaking
    sessionState?.startsWith("failed") == true -> R.string.fingerprint_status_failed
    else -> R.string.fingerprint_status_uninitialized
}
