package com.bitchat.android.onboarding

import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject

/** The checks for a radio that is off which the user chose to go on without. */
data class SkippedRadios(val bluetooth: Boolean = false, val location: Boolean = false)

/**
 * Remembers which radio checks the user skipped during the current Activity session (survives
 * configuration changes, resets on full process/Activity exit).
 */
@ActivityRetainedScoped
class RadioSkipSession @Inject constructor() {
    @Volatile
    var skipped = SkippedRadios()
        private set

    fun skipBluetooth() {
        skipped = skipped.copy(bluetooth = true)
    }

    fun skipLocation() {
        skipped = skipped.copy(location = true)
    }
}
