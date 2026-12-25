package com.bitchat.android.protocol

/** How far from now a public message may have been sent for peers to pass it on, as on iOS. */
object PublicMessageWindow {
    const val MAX_AGE_MS: Long = 6 * 60 * 60 * 1000L     // 6 hours
    const val FUTURE_SKEW_MS: Long = 2 * 60 * 1000L      // 2 minutes
}
