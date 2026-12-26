package com.bitchat.android.noise

import java.util.concurrent.ConcurrentHashMap

/**
 * The session each replacement took over from. Like WireGuard's "previous" slot, it only decrypts
 * packets the peer sent before it switched; nothing is encrypted under it. Changes are guarded by
 * the monitor of the owning [NoiseSessionManager].
 */
internal class PreviousNoiseSessions {
    /** A replaced session, kept only to decrypt packets that were already in flight under it. */
    private class PreviousSession(val session: NoiseSession, val replacedAtMs: Long)

    private val previousSessions = ConcurrentHashMap<String, PreviousSession>()

    val size: Int get() = previousSessions.size

    fun isNotEmpty(): Boolean = previousSessions.isNotEmpty()

    fun put(peerID: String, replaced: NoiseSession, nowMs: Long) {
        previousSessions.put(peerID, PreviousSession(replaced, nowMs))?.session?.destroy()
    }

    fun remove(peerID: String) {
        previousSessions.remove(peerID)?.session?.destroy()
    }

    /** Returns the plaintext and the session that decrypted it, or null if there is none. */
    fun decrypt(
        encryptedData: ByteArray,
        peerID: String,
        nowMs: Long
    ): Pair<ByteArray, NoiseSession>? {
        val previous = previousSessions[peerID] ?: return null
        if (isExpired(previous, nowMs)) {
            if (previousSessions.remove(peerID, previous)) previous.session.destroy()
            return null
        }
        val plaintext = runCatching { previous.session.decrypt(encryptedData) }.getOrNull()
            ?: return null
        return plaintext to previous.session
    }

    fun removeExpired(nowMs: Long) {
        previousSessions.entries.toList().forEach { (peerID, previous) ->
            if (isExpired(previous, nowMs) && previousSessions.remove(peerID, previous)) {
                previous.session.destroy()
            }
        }
    }

    fun destroyAll() {
        previousSessions.values.forEach { it.session.destroy() }
        previousSessions.clear()
    }

    private fun isExpired(previous: PreviousSession, nowMs: Long): Boolean =
        nowMs - previous.replacedAtMs >= NoiseSessionManager.PREVIOUS_SESSION_LIFETIME_MS
}
