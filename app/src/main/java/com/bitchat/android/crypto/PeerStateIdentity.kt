package com.bitchat.android.crypto

import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.PeerCapabilities

/** Keep the advertised Ed25519 key and the signed Noise alias on one identity. */
internal class PeerStateIdentity(
    private val signingPublicKey: () -> ByteArray,
    private val rotationBinding: () -> ByteArray?
) {
    private val keyLock = Any()
    private var available = true

    fun localPeerState(includeRotation: Boolean): AuthenticatedPeerState = checkNotNull(read {
        AuthenticatedPeerState(
            capabilities = PeerCapabilities.LOCAL_SUPPORTED,
            signingPublicKey = signingPublicKey(),
            rotationBinding = if (includeRotation) runCatching { rotationBinding() }.getOrNull() else null
        )
    }) { "Peer identity unavailable during or after an incomplete wipe" }

    fun <T> read(action: () -> T): T? = synchronized(keyLock) {
        if (available) action() else null
    }

    // Serialize wipes separately. Shutdown can wait for a Noise callback that
    // reads peer state, so release the read lock before shutting down sessions.
    @Synchronized
    fun replace(wipe: () -> Boolean): Boolean {
        synchronized(keyLock) { available = false }
        val complete = wipe()
        synchronized(keyLock) { available = complete }
        return complete
    }
}
