package com.bitchat.android.onboarding

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether this install still gets the First Hop welcome. Only fresh installs do, once: an update
 * keeps people who already know the app out of it, and so does having been through the onboarding
 * of an earlier version.
 */
@Singleton
class WelcomeHistory internal constructor(
    private val prefs: SharedPreferences,
    isFreshInstall: () -> Boolean
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        // Kept across a panic wipe, like the other device choices there.
        context.getSharedPreferences("bitchat_permissions", Context.MODE_PRIVATE),
        { context.isFreshInstall() }
    )

    private val _isDue = MutableStateFlow(decide(isFreshInstall))
    val isDue: StateFlow<Boolean> = _isDue.asStateFlow()

    /** Finished or skipped: it is not shown again. */
    fun finish() {
        prefs.edit { putBoolean(KEY_SEEN, true) }
        _isDue.value = false
    }

    private fun decide(isFreshInstall: () -> Boolean): Boolean {
        if (prefs.getBoolean(KEY_SEEN, false)) return false
        if (prefs.getBoolean(LEGACY_ONBOARDED, false) || !isFreshInstall()) {
            // Decided for good, so that a later update cannot change the answer either way.
            prefs.edit { putBoolean(KEY_SEEN, true) }
            return false
        }
        return true
    }

    internal companion object {
        const val KEY_SEEN = "welcome_seen"

        /** Written by the onboarding of earlier versions once it was done. */
        const val LEGACY_ONBOARDED = "first_time_onboarding_complete"
    }
}

/**
 * Installed and never updated since. An update installed before the first launch, such as a store
 * auto-update, counts as an update: the welcome is then skipped, which errs on the quiet side.
 */
private fun Context.isFreshInstall(): Boolean = runCatching {
    val info = packageManager.getPackageInfo(packageName, 0)
    info.firstInstallTime > 0L && info.firstInstallTime == info.lastUpdateTime
}.getOrDefault(false)
