package com.bitchat.android.panic

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process

/**
 * Lightweight helper Activity running in a dedicated `:restart` process (the ProcessPhoenix
 * pattern).
 *
 * Calling `startActivity()` and `exit(0)` in the *same* process races with Android's
 * ActivityTaskManagerService across OEM skins: ATMS routes the launch onto the dying main
 * process record and frequently drops it when that process exits. Running the relaunch from a
 * separate foreground helper process guarantees the old main process is dead before the fresh
 * launcher Activity starts.
 */
class ProcessRestartActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val mainPid = intent.getIntExtra(EXTRA_MAIN_PID, -1)
        if (mainPid > 0 && mainPid != Process.myPid()) {
            try {
                Process.killProcess(mainPid)
            } catch (_: Exception) {
            }
        }

        val relaunchIntent = extractRelaunchIntent(intent)
            ?: packageManager.getLaunchIntentForPackage(packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }

        if (relaunchIntent != null) {
            try {
                startActivity(relaunchIntent)
            } catch (_: Exception) {
            }
        }

        finish()
        Runtime.getRuntime().exit(0)
    }

    private fun extractRelaunchIntent(source: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            source.getParcelableExtra(EXTRA_RELAUNCH_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            source.getParcelableExtra(EXTRA_RELAUNCH_INTENT)
        }

    companion object {
        internal const val EXTRA_MAIN_PID = "bitchat.restart.main_pid"
        internal const val EXTRA_RELAUNCH_INTENT = "bitchat.restart.relaunch_intent"

        fun createIntent(context: Context, mainPid: Int, relaunchIntent: Intent): Intent =
            Intent(context, ProcessRestartActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
                putExtra(EXTRA_MAIN_PID, mainPid)
                putExtra(EXTRA_RELAUNCH_INTENT, relaunchIntent)
            }
    }
}
