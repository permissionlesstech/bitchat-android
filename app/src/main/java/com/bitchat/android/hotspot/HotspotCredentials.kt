package com.bitchat.android.hotspot

import android.util.Log
import java.security.SecureRandom

/** The network name and password of the hotspot, kept so that those who joined can come back. */
internal class HotspotCredentials {
    private companion object {
        const val TAG = "HotspotMgr"

        // SSID and password configuration
        const val SSID_SUFFIX_LENGTH = 8
        const val PASSWORD_LENGTH = 16

        // Characters to use for random generation (excluding confusing ones)
        const val RANDOM_CHARS = "ABCDEFGHJKLMNPQRTUVWXY34679" // No 0,O,5,S,1,l,I
    }

    private val random = SecureRandom()

    var ssid: String? = null
    var password: String? = null

    /** From Android 10 on we name the network. Before, the system does, and tells us later. */
    fun generateIfMissing() {
        if (ssid == null || password == null) {
            ssid = generateSsid()
            password = generatePassword()
            Log.d(TAG, "Generated new credentials: SSID=$ssid")
        } else {
            Log.d(TAG, "Using saved credentials: SSID=$ssid")
        }
    }

    /**
     * Generate random SSID.
     * Format: DIRECT-BC-XXXXXXXX
     */
    private fun generateSsid(): String {
        val suffix = (1..SSID_SUFFIX_LENGTH)
            .map { RANDOM_CHARS[random.nextInt(RANDOM_CHARS.length)] }
            .joinToString("")
        return "${HotspotStartupPolicy.SSID_PREFIX}$suffix"
    }

    /**
     * Generate random password.
     * 16 characters, excluding confusing characters.
     */
    private fun generatePassword(): String {
        return (1..PASSWORD_LENGTH)
            .map { RANDOM_CHARS[random.nextInt(RANDOM_CHARS.length)] }
            .joinToString("")
    }
}
