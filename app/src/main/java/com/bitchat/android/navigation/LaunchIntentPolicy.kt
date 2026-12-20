package com.bitchat.android.navigation

/**
 * Decides whether the launch [android.content.Intent] on `MainActivity` was already handled so
 * activity recreation or post-panic relaunches never replay stale notification/verification deep
 * links.
 */
object LaunchIntentPolicy {
    fun launchIntentAlreadyHandled(
        hasSavedInstanceState: Boolean,
        alreadyHandledInRetainedSession: Boolean,
        launchedFromHistory: Boolean = false
    ): Boolean = hasSavedInstanceState || alreadyHandledInRetainedSession || launchedFromHistory
}
