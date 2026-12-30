package com.bitchat.android.wifiaware

import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareSession

/** The attached Aware session and the two discovery sessions opened on it. */
internal class WifiAwareSessions {
    @Volatile var aware: WifiAwareSession? = null
    @Volatile var publish: PublishDiscoverySession? = null
    @Volatile var subscribe: SubscribeDiscoverySession? = null

    /** Closes everything for a requested stop. A failure ends the cleanup of the caller. */
    fun close() {
        publish?.close();   publish   = null
        subscribe?.close(); subscribe = null
        aware?.close(); aware = null
    }

    /** Closes everything, even when a session fails to close. */
    fun closeForPanic() {
        try { publish?.close() } catch (_: Exception) { }
        publish = null
        try { subscribe?.close() } catch (_: Exception) { }
        subscribe = null
        try { aware?.close() } catch (_: Exception) { }
        aware = null
    }

    /** What is open right now, for a cleanup that may run next to the start of a new session. */
    fun snapshot() = Snapshot(publish, subscribe, aware)

    inner class Snapshot(
        private val oldPublish: PublishDiscoverySession?,
        private val oldSubscribe: SubscribeDiscoverySession?,
        private val oldAware: WifiAwareSession?
    ) {
        fun close() {
            try { oldPublish?.close() } catch (_: Exception) { }
            try { oldSubscribe?.close() } catch (_: Exception) { }
            try { oldAware?.close() } catch (_: Exception) { }
        }

        /** Forgets the closed sessions, but none that replaced them. */
        fun forget() {
            if (publish === oldPublish) publish = null
            if (subscribe === oldSubscribe) subscribe = null
            if (aware === oldAware) aware = null
        }
    }
}
