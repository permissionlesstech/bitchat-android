package com.bitchat.android.navigation

import android.content.Intent
import com.bitchat.android.onboarding.AppPhase
import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject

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

    /**
     * Whether a pending intent can be opened now. It waits for startup and for the welcome, whose
     * back stack has no chat to open it on; it is delivered once both are done.
     */
    fun canDeliver(phase: AppPhase, welcomeDue: Boolean): Boolean =
        phase == AppPhase.READY && !welcomeDue
}

/**
 * Retained per-session state for pending notification and verification deep-link intents.
 *
 * Surviving configuration changes guarantees that rotating the device before [com.bitchat.android.onboarding.AppPhase.READY]
 * (or receiving `onNewIntent` while on `StartupErrorRoute`) delivers the intent once `READY` is
 * reached, while still suppressing replays after rotation post-handling, process death, Recents
 * relaunches, or panic wipes.
 */
@ActivityRetainedScoped
class LaunchIntentState @Inject constructor() {
    var handled: Boolean = false
        private set

    var pendingIntent: Intent? = null
        private set

    fun onCreateIntent(
        intent: Intent,
        hasSavedInstanceState: Boolean,
        launchedFromHistory: Boolean,
        staleSavedScreens: Boolean
    ) {
        if (staleSavedScreens || launchedFromHistory) {
            pendingIntent = null
            handled = true
            return
        }
        // If a pending intent already survived a configuration change before READY, keep it.
        if (pendingIntent != null && !handled) {
            return
        }
        val alreadyHandled = LaunchIntentPolicy.launchIntentAlreadyHandled(
            hasSavedInstanceState = hasSavedInstanceState,
            alreadyHandledInRetainedSession = handled,
            launchedFromHistory = launchedFromHistory
        )
        if (alreadyHandled) {
            pendingIntent = null
            handled = true
        } else {
            pendingIntent = intent
            handled = false
        }
    }

    fun onNewIntent(intent: Intent, launchedFromHistory: Boolean) {
        if (launchedFromHistory) return
        pendingIntent = intent
        handled = false
    }

    fun consumePendingIntent(): Intent? {
        val next = pendingIntent ?: return null
        pendingIntent = null
        handled = true
        return next
    }
}
