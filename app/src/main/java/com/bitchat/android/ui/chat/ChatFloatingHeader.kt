package com.bitchat.android.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import com.bitchat.android.core.ui.component.button.QuickTaps
import com.bitchat.android.core.ui.component.sheet.pageTop
import com.bitchat.android.core.ui.readableContentWidth

/** The header of the public chat, positioned over the messages and unmoved by the keyboard. */
@Composable
internal fun ChatFloatingHeader(
    currentChannel: String?,
    nickname: String,
    viewModel: ChatViewModel,
    colorScheme: ColorScheme,
    onMessagesClick: () -> Unit,
    onProfileClick: () -> Unit,
    avatarTaps: QuickTaps,
    onLocationChannelsClick: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().zIndex(1f)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                // Solid paper, extended under the transparent status bar so the system bar reads as
                // part of the app and no scrolled text shows through behind the title.
                .background(colorScheme.background)
                .windowInsetsPadding(WindowInsets.pageTop) // Extend into status bar area
                .readableContentWidth()
        ) {
            // No TopAppBar: it silently injects a 4.dp horizontal pad plus a 12.dp title inset and
            // applies its own minimum heights, which made the header's spacing impossible to specify
            // exactly. Height and edge insets belong to each header variant, so that a conversation
            // header rendered here and one rendered in a sheet are laid out identically.
            ChatHeaderContent(
                currentChannel = currentChannel,
                nickname = nickname,
                viewModel = viewModel,
                onBackClick = { viewModel.switchToChannel(null) },
                onMessagesClick = onMessagesClick,
                onProfileClick = onProfileClick,
                avatarTaps = avatarTaps,
                onLocationChannelsClick = onLocationChannelsClick
            )
        }
        ConversationHeaderFade()
    }
}
