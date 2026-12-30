package com.bitchat.android.nostr.relay

import com.bitchat.android.geohash.LiveLocationPrivacyGate

/** Whether an action may use the network. One without a token does not depend on the live location. */
internal fun isNetworkActionAllowed(liveLocationToken: Long?): Boolean =
    liveLocationToken == null || LiveLocationPrivacyGate.accepts(liveLocationToken)

/**
 * Runs [action] unless access to the live location was lost. With a token it runs under the read
 * lock of [LiveLocationPrivacyGate], so it must not change the consent state itself.
 */
internal fun runNetworkAction(
    liveLocationToken: Long?,
    action: () -> Unit
): Boolean = if (liveLocationToken == null) {
    action()
    true
} else {
    LiveLocationPrivacyGate.runIfAllowed(liveLocationToken, action)
}
