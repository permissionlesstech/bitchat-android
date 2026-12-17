package com.bitchat.android.ui.reactions

import android.content.Context
import android.view.ContextThemeWrapper
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.emoji2.emojipicker.EmojiPickerView
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss

/** Every emoji the device can draw, with skin tones and recently used ones. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EmojiPickerSheet(
    onEmoji: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    BitchatBottomSheet(onDismissRequest = onDismiss) {
        val dismiss = LocalSheetDismiss.current
        val haptic = LocalHapticFeedback.current
        val currentOnPicked by rememberUpdatedState { emoji: String ->
            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            onEmoji(emoji)
            dismiss?.invoke() ?: onDismiss()
        }
        // A platform view follows its context's theme, not the one chosen in the app.
        val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        key(isDark) {
            AndroidView(
                factory = { context ->
                    val theme = if (isDark) R.style.Theme_EmojiPicker_Dark else R.style.Theme_EmojiPicker_Light
                    EmojiPickerView(ContextThemeWrapper(context, theme)).apply {
                        setOnEmojiPickedListener { currentOnPicked(it.emoji) }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(420.dp)
                    .padding(top = 16.dp, start = 8.dp, end = 8.dp),
            )
        }
    }
}

/** Forgets recently used emoji and skin tones, which the picker library stores on its own. */
internal fun clearEmojiPickerHistory(context: Context): Boolean =
    context.getSharedPreferences(EMOJI_PICKER_PREFERENCES, Context.MODE_PRIVATE)
        .edit()
        .clear()
        .commit()

/** `DefaultRecentEmojiProvider` and `StickyVariantProvider` in emoji2-emojipicker. */
internal const val EMOJI_PICKER_PREFERENCES = "androidx.emoji2.emojipicker.preferences"
