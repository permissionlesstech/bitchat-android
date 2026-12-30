package com.bitchat.android.nostr.relay

import java.util.concurrent.atomic.AtomicBoolean

/** Whether relays should be connected at the moment, and whether the device has a network for it. */
internal class RelaySessionState {
    val desiredConnected = AtomicBoolean(false)

    // Network connectivity awareness: pause reconnect churn when offline and heal immediately on return.
    val networkAvailable = AtomicBoolean(true)
}
