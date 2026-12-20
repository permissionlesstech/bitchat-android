package com.bitchat.android.mesh

import com.bitchat.android.util.hexPeerIdToByteArray
import com.bitchat.android.util.toHexString
import java.security.MessageDigest

/**
 * Shared helpers for mesh packet handling.
 */
object MeshPacketUtils {
    private val sha256ThreadLocal = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

    /**
     * Convert hex string peer ID to binary data (8 bytes), matching iOS behavior.
     */
    fun hexStringToByteArray(hexString: String): ByteArray = hexPeerIdToByteArray(hexString)

    /**
     * Hash payloads to a stable hex ID for transfer tracking.
     */
    fun sha256Hex(bytes: ByteArray): String = try {
        val md = sha256ThreadLocal.get()!!
        md.reset()
        md.update(bytes)
        md.digest().toHexString()
    } catch (_: Exception) {
        bytes.size.toString(16)
    }
}
