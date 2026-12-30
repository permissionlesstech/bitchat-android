package com.bitchat.android.noise

/** Sliding window replay protection for transport nonces, matching the iOS implementation. */
internal object NoiseReplayWindow {
    private const val REPLAY_WINDOW_SIZE = 1024
    const val REPLAY_WINDOW_BYTES = REPLAY_WINDOW_SIZE / 8 // 128 bytes

    /**
     * Check if nonce is valid for replay protection (matching iOS implementation)
     */
    fun isValidNonce(receivedNonce: Long, highestReceivedNonce: Long, replayWindow: ByteArray): Boolean {
        if (receivedNonce + REPLAY_WINDOW_SIZE <= highestReceivedNonce) {
            return false  // Too old, outside window
        }
        
        if (receivedNonce > highestReceivedNonce) {
            return true  // Always accept newer nonces
        }
        
        val offset = (highestReceivedNonce - receivedNonce).toInt()
        val byteIndex = offset / 8
        val bitIndex = offset % 8
        
        return (replayWindow[byteIndex].toInt() and (1 shl bitIndex)) == 0  // Not yet seen
    }
    
    /**
     * Copying wrapper so tests can observe the window without sharing the session buffer.
     */
    fun markNonceAsSeen(receivedNonce: Long, highestReceivedNonce: Long, replayWindow: ByteArray): Pair<Long, ByteArray> {
        val copy = replayWindow.copyOf()
        val highest = markNonceAsSeenInPlace(receivedNonce, highestReceivedNonce, copy)
        return Pair(highest, copy)
    }

    /**
     * Mark nonce as seen in replay window in-place (caller must hold cipherLock).
     * Returns the updated highestReceivedNonce.
     * Older seen bits shift left as highestReceivedNonce advances.
     */
    fun markNonceAsSeenInPlace(receivedNonce: Long, highestReceivedNonce: Long, replayWindow: ByteArray): Long {
        var newHighestReceivedNonce = highestReceivedNonce

        if (receivedNonce > highestReceivedNonce) {
            val shift = (receivedNonce - highestReceivedNonce).toInt()

            if (shift >= REPLAY_WINDOW_SIZE) {
                replayWindow.fill(0)
            } else {
                val byteShift = shift ushr 3
                val bitShift = shift and 7
                for (i in (REPLAY_WINDOW_BYTES - 1) downTo 0) {
                    val sourceByteIndex = i - byteShift
                    var newByte = 0
                    if (sourceByteIndex >= 0) {
                        // Bit index (offset = highestReceivedNonce - nonce) increases as
                        // highestReceivedNonce advances, so older seen bits shift LEFT toward
                        // higher bit/byte offsets and carry from lower bytes.
                        newByte = (replayWindow[sourceByteIndex].toInt() and 0xFF) shl bitShift
                        if (sourceByteIndex > 0 && bitShift != 0) {
                            newByte = newByte or ((replayWindow[sourceByteIndex - 1].toInt() and 0xFF) ushr (8 - bitShift))
                        }
                    }
                    replayWindow[i] = (newByte and 0xFF).toByte()
                }
            }

            newHighestReceivedNonce = receivedNonce
            replayWindow[0] = (replayWindow[0].toInt() or 1).toByte()
        } else {
            val offset = (highestReceivedNonce - receivedNonce).toInt()
            val byteIndex = offset ushr 3
            val bitIndex = offset and 7
            replayWindow[byteIndex] = (replayWindow[byteIndex].toInt() or (1 shl bitIndex)).toByte()
        }

        return newHighestReceivedNonce
    }
}
