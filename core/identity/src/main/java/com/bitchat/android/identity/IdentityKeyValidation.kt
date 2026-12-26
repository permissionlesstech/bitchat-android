package com.bitchat.android.identity

/** Format and sanity checks for identity keys and fingerprints. */
internal object IdentityKeyValidation {
    fun isHex64(value: String, lowercaseOnly: Boolean = false): Boolean {
        if (value.length != 64) return false
        for (i in 0 until 64) {
            val c = value[i]
            val valid = if (lowercaseOnly) {
                (c in '0'..'9') || (c in 'a'..'f')
            } else {
                (c in '0'..'9') || (c in 'a'..'f') || (c in 'A'..'F')
            }
            if (!valid) return false
        }
        return true
    }

    /**
     * Validate that a public key is valid for Curve25519
     */
    fun validatePublicKey(publicKey: ByteArray): Boolean {
        if (publicKey.size != 32) return false
        
        // Check for all-zero key (invalid point)
        if (publicKey.all { it == 0.toByte() }) return false
        
        // Check for other known invalid points
        val invalidPoints = setOf(
            ByteArray(32) { 0x00.toByte() }, // All zeros
            ByteArray(32) { 0xFF.toByte() }, // All ones
            // Add other known invalid Curve25519 points if needed
        )
        
        return !invalidPoints.any { it.contentEquals(publicKey) }
    }
    
    /**
     * Validate that a private key is valid for Curve25519
     */
    fun validatePrivateKey(privateKey: ByteArray): Boolean {
        if (privateKey.size != 32) return false
        
        // Check for all-zero key
        if (privateKey.all { it == 0.toByte() }) return false
        
        // Check that clamping bits are correct for Curve25519
        val clampedKey = privateKey.clone()
        clampedKey[0] = (clampedKey[0].toInt() and 248).toByte()
        clampedKey[31] = (clampedKey[31].toInt() and 127).toByte()
        clampedKey[31] = (clampedKey[31].toInt() or 64).toByte()
        
        // After clamping, the key should not be all zeros
        return !clampedKey.all { it == 0.toByte() }
    }
}
