package com.bitchat.android.service.notifications

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.Person
import androidx.core.content.LocusIdCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/** The shortcuts that make Android list the notification of a chat as a conversation. */
internal class ConversationShortcuts(
    private val context: Context,
    private val resolveIcon: () -> IconCompat
) {
    companion object {
        private const val TAG = "NotificationManager"
        private const val MAX_SHORTCUT_LABEL_CHARS = 40

        fun removeAll(context: Context) {
            val shortcutIDs = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }
            ShortcutManagerCompat.removeAllDynamicShortcuts(context)
            if (shortcutIDs.isNotEmpty()) {
                ShortcutManagerCompat.removeLongLivedShortcuts(context, shortcutIDs)
            }
        }
    }

    fun idOf(conversationID: String): String =
        "dm_" + java.util.UUID.nameUUIDFromBytes(
            conversationID.lowercase().toByteArray(Charsets.UTF_8)
        ).toString()

    fun publish(
        shortcutID: String,
        shortLabel: String,
        person: Person,
        contentIntent: Intent
    ) {
        // Android rejects a shortcut it cannot accept, or any while the user is locked. The message
        // must be shown regardless.
        try {
            val shortcut = ShortcutInfoCompat.Builder(context, shortcutID)
                .setShortLabel(truncateShortcutLabel(shortLabel))
                .setLongLived(true)
                .setPerson(person)
                .setLocusId(LocusIdCompat(shortcutID))
                .setIcon(resolveIcon())
                .setIntent(Intent(contentIntent).apply { action = Intent.ACTION_VIEW })
                .build()
            ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
        } catch (error: IllegalArgumentException) {
            Log.w(TAG, "Failed to publish conversation shortcut: ${error.message}")
        } catch (error: IllegalStateException) {
            Log.w(TAG, "Failed to publish conversation shortcut: ${error.message}")
        }
    }

    fun remove(conversationID: String) {
        val shortcutIDs = listOf(idOf(conversationID))
        ShortcutManagerCompat.removeDynamicShortcuts(context, shortcutIDs)
        ShortcutManagerCompat.removeLongLivedShortcuts(
            context,
            shortcutIDs
        )
    }

    private fun truncateShortcutLabel(label: String): String {
        if (label.length <= MAX_SHORTCUT_LABEL_CHARS) return label
        val end = if (Character.isHighSurrogate(label[MAX_SHORTCUT_LABEL_CHARS - 1])) {
            MAX_SHORTCUT_LABEL_CHARS - 1
        } else {
            MAX_SHORTCUT_LABEL_CHARS
        }
        return label.substring(0, end).trimEnd()
    }
}
