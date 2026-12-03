package com.bitchat.android.panic

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Opens the launcher Activity in a fresh task and ends the process, so the system starts the app
 * again in a new one. After a panic the marker is still set then, and the new process wipes the
 * sandbox again before anything reads storage. After a quit the app was opened during, the new
 * process starts from the stored settings.
 *
 * The process ends whether or not the Activity opens. Asked to reopen only if in front, it opens
 * nothing unless this app holds the resumed Activity on top, as the system sees it right now:
 * after Home or with the Recents screen up it does not, and the app stays where the person left
 * it. The next launch, whoever starts it, then finishes what was pending.
 */
class AppProcessRestarter @Inject constructor(
    @ApplicationContext private val context: Context,
) : ProcessRestarter {
    override fun restart(reopenOnlyIfInFront: Boolean) {
        try {
            if (shouldReopen(reopenOnlyIfInFront, ::importance)) {
                context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    context.startActivity(launch)
                }
            }
        } catch (e: Exception) {
            // The process ends anyway; the person opens the app again, and a pending wipe finishes then.
            Log.e(TAG, "Could not schedule the relaunch: ${e.javaClass.simpleName}")
        } finally {
            Runtime.getRuntime().exit(0)
        }
    }

    /** How the system ranks this process now; foreground only while it holds the top resumed Activity. */
    private fun importance(): Int =
        ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance

    internal companion object {
        private const val TAG = "AppProcessRestarter"

        /**
         * Whether to open the app again. When the importance cannot be read, nothing is opened:
         * a dead process with a pending wipe is a safe end, the app in front of someone who left
         * it is not.
         */
        fun shouldReopen(onlyIfInFront: Boolean, importance: () -> Int): Boolean {
            if (!onlyIfInFront) return true
            return try {
                importance() == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            } catch (_: Exception) {
                false
            }
        }
    }
}
