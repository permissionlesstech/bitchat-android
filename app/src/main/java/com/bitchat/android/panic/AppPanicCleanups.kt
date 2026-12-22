package com.bitchat.android.panic

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.pm.ShortcutManagerCompat
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.service.notifications.NotificationManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cancels all system notifications and removes dynamic conversation shortcuts on panic.
 */
@Singleton
class NotificationsPanicCleanup @Inject constructor(
    @ApplicationContext private val context: Context
) : PanicCleanup {
    override fun clear(): Boolean = runCatching {
        NotificationManager.clearAllLiveManagers(context, removeConversationShortcuts = false)
        NotificationManagerCompat.from(context).cancelAll()
        val shortcutFlags = ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or
            ShortcutManagerCompat.FLAG_MATCH_CACHED or
            ShortcutManagerCompat.FLAG_MATCH_PINNED
        val shortcutIds = ShortcutManagerCompat.getShortcuts(context, shortcutFlags).map { it.id }
        ShortcutManagerCompat.removeAllDynamicShortcuts(context)
        if (shortcutIds.isNotEmpty()) {
            ShortcutManagerCompat.removeLongLivedShortcuts(context, shortcutIds)
            ShortcutManagerCompat.disableShortcuts(context, shortcutIds, null)
        }
        true
    }.getOrElse { e ->
        Log.e("NotificationsPanic", "Failed to clear notifications/shortcuts: ${e.javaClass.simpleName}")
        false
    }
}

/**
 * Clears the system clipboard on panic so copied messages, keys, or Cashu tokens do not linger.
 */
@Singleton
class ClipboardPanicCleanup @Inject constructor(
    @ApplicationContext private val context: Context
) : PanicCleanup {
    override fun clear(): Boolean = runCatching {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            clipboard.clearPrimaryClip()
        } else {
            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        }
        true
    }.getOrElse { e ->
        Log.e("ClipboardPanic", "Failed to clear clipboard: ${e.javaClass.simpleName}")
        false
    }
}

/**
 * Clears in-memory debug logs, packet buffers and Tor logs on panic.
 */
@Singleton
class DebugBuffersPanicCleanup @Inject constructor(
    private val debugSettingsManager: DebugSettingsManager,
    private val torManager: ArtiTorManager
) : PanicCleanup {
    override fun clear(): Boolean = runCatching {
        debugSettingsManager.clearDebugMessages()
        torManager.log.clear()
        true
    }.getOrElse { e ->
        Log.e("DebugBuffersPanic", "Failed to clear debug buffers: ${e.javaClass.simpleName}")
        false
    }
}
