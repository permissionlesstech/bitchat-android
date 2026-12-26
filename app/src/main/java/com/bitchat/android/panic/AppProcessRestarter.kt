package com.bitchat.android.panic

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Restarts the app into a fresh process via [ProcessRestartActivity] (`android:process=":restart"`),
 * or terminates the current process silently if the user has already left the app.
 */
@Singleton
class AppProcessRestarter @Inject constructor(
    @ApplicationContext private val context: Context,
) : ProcessRestarter {

    override fun restart(reopenOnlyIfInFront: Boolean) {
        try {
            if (shouldReopen(reopenOnlyIfInFront, ::importance)) {
                context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    val helper = ProcessRestartActivity.createIntent(
                        context = context,
                        mainPid = Process.myPid(),
                        relaunchIntent = launch,
                    )
                    context.startActivity(helper)
                }
            }
        } catch (e: Exception) {
            // The process still exits so any pending panic wipe completes on next launch.
            Log.e(TAG, "Could not schedule process restart: ${e.javaClass.simpleName}")
        } finally {
            try {
                Process.killProcess(Process.myPid())
            } catch (_: Exception) {
            }
            Runtime.getRuntime().exit(0)
        }
    }

    private fun importance(): Int =
        ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance

    internal companion object {
        private const val TAG = "AppProcessRestarter"

        /**
         * Returns true when the app should reopen in front. When [onlyIfInFront] is true and
         * importance cannot be determined, fails safe by returning false (process exits cleanly
         * without stealing focus).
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
