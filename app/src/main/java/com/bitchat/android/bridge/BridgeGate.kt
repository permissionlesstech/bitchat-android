package com.bitchat.android.bridge

import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.mesh.BridgeOutboundPolicy
import java.util.concurrent.atomic.AtomicReference

/**
 * What the bridge may do right now. Any thread may read it, and queued work checks it again right
 * before it sends or shows anything.
 */
internal class BridgeGate {
    val outboundPolicy = AtomicReference(BridgeOutboundPolicy.DENIED)

    @Volatile
    var enabled = false

    @Volatile
    var panicQuiesced = false

    fun runWithLiveConsent(
        liveLocationToken: Long?,
        action: () -> Boolean
    ): Boolean {
        if (panicQuiesced) return false
        if (liveLocationToken == null) return action()
        var succeeded = false
        val allowed = LiveLocationPrivacyGate.runIfAllowed(liveLocationToken) {
            succeeded = action()
        }
        return allowed && succeeded
    }
}
