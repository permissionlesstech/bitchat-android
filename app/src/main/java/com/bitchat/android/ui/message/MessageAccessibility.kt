package com.bitchat.android.ui.message

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.bitchat.android.R
import com.bitchat.android.core.ui.getStringOrFallback
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType

internal fun selectIncomingAnnouncementTarget(
    messages: List<BitchatMessage>,
    enteringIds: Set<String>,
    myPeerId: String,
): BitchatMessage? {
    if (enteringIds.isEmpty()) return null
    return messages
        .asReversed()
        .filter { it.id in enteringIds && !it.isFromSelf(myPeerId) }
        .maxByOrNull { it.timestamp.time }
}

@Composable
internal fun IncomingMessageAccessibilityAnnouncer(
    messages: List<BitchatMessage>,
    enteringIds: Set<String>,
    myPeerId: String,
    enabled: Boolean,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val target = remember(messages, enteringIds, myPeerId) {
        selectIncomingAnnouncementTarget(
            messages = messages,
            enteringIds = enteringIds,
            myPeerId = myPeerId,
        )
    }
    val latestEnabled by rememberUpdatedState(enabled)
    LaunchedEffect(target?.id) {
        val message = target ?: return@LaunchedEffect
        if (!latestEnabled) return@LaunchedEffect
        val accessibilityManager =
            context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        if (accessibilityManager?.isEnabled != true) return@LaunchedEffect
        val preview = messagePreviewForAccessibility(context, message)
        val announcement = getStringOrFallback(
            context,
            R.string.a11y_incoming_message,
            "New message from ${message.sender}: $preview",
            message.sender,
            preview,
        )
        @Suppress("DEPRECATION")
        view.announceForAccessibility(announcement)
    }
}

private fun messagePreviewForAccessibility(context: Context, message: BitchatMessage): String {
    return when (message.type) {
        BitchatMessageType.Message ->
            message.content.replace('\n', ' ').trim().take(120)
        BitchatMessageType.Audio ->
            getStringOrFallback(context, R.string.a11y_incoming_voice_message, "Voice message")
        BitchatMessageType.Image ->
            getStringOrFallback(context, R.string.cd_image, "Image")
        BitchatMessageType.Video ->
            getStringOrFallback(context, R.string.cd_video, "Video")
        BitchatMessageType.File ->
            getStringOrFallback(context, R.string.cd_file, "File")
    }.ifBlank { "…" }
}
