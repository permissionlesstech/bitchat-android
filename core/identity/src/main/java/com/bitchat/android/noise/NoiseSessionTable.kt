package com.bitchat.android.noise

import java.util.concurrent.ConcurrentHashMap

/**
 * Every peer's sessions by role: the live one, the replacement still being negotiated, and the one
 * last replaced. Changes are guarded by the monitor of the owning [NoiseSessionManager].
 */
internal class NoiseSessionTable {
    val live = ConcurrentHashMap<String, NoiseSession>()
    // A replacement handshake must complete, proving its authenticated static-key binding, before
    // it can take over from a working transport session. Candidates for either role stay outside
    // the active map, so the established session keeps working while they run.
    val candidates = ConcurrentHashMap<String, NoiseSession>()
    val previous = PreviousNoiseSessions()

    /** Whether any handshake or replaced session has to be expired later. */
    fun needsSweep(): Boolean =
        live.values.any { it.isHandshaking() } ||
            candidates.values.any { it.isHandshaking() } ||
            previous.isNotEmpty()

    /**
     * Makes the completed replacement [next] the live session. Returns whether the session it
     * replaces was established, and so stays available for decryption only, for
     * [NoiseSessionManager.PREVIOUS_SESSION_LIFETIME_MS].
     */
    fun promoteReplacement(peerID: String, next: NoiseSession, nowMs: Long): Boolean {
        val replaced = live.put(peerID, next)
        if (replaced == null || replaced === next) return false
        if (!replaced.isEstablished()) {
            replaced.destroy()
            return false
        }
        previous.put(peerID, replaced, nowMs)
        return true
    }

    fun remove(peerID: String) {
        live.remove(peerID)?.destroy()
        candidates.remove(peerID)?.destroy()
        previous.remove(peerID)
    }

    fun destroyAll() {
        live.values.forEach { it.destroy() }
        candidates.values.forEach { it.destroy() }
        previous.destroyAll()
        live.clear()
        candidates.clear()
    }

    fun getDebugInfo(): String = buildString {
        appendLine("=== Noise Session Manager Debug ===")
        appendLine("Active sessions: ${live.size}")
        appendLine("Replacement candidates: ${candidates.size}")
        appendLine("Previous sessions: ${previous.size}")
        appendLine("")

        if (live.isNotEmpty()) {
            appendLine("Sessions:")
            live.forEach { (peerID, session) ->
                appendLine("  $peerID: ${session.getState()}")
            }
        }
    }
}
