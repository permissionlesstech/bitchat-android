package com.bitchat.android.ui.chat

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.chat.ConversationSummary
import com.bitchat.android.core.ui.component.paper.IslandTarget
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.pressScaleClickable
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette

/** What waits behind the messages button. */
internal enum class MessagesMark { NONE, UNREAD, ALERT }

/**
 * Someone asking for help in a group outranks everything until it ends, also in a muted group.
 * Apart from that muted conversations stay quiet.
 */
internal fun messagesMark(
    conversations: List<ConversationSummary>,
    joinedChannels: Set<String>,
    unreadChannelMessages: Map<String, Int>
): MessagesMark = when {
    conversations.any { it.crewAlerts.isNotEmpty() } -> MessagesMark.ALERT
    conversations.any { !it.isMuted && (it.unreadCount > 0 || it.isNewGroup) } ||
        joinedChannels.any { (unreadChannelMessages[it] ?: 0) > 0 } -> MessagesMark.UNREAD
    else -> MessagesMark.NONE
}

@Composable
internal fun rememberMessagesMark(viewModel: ChatViewModel): MessagesMark {
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val joinedChannels by viewModel.joinedChannels.collectAsStateWithLifecycle()
    val unreadChannelMessages by viewModel.unreadChannelMessages.collectAsStateWithLifecycle()
    return messagesMark(conversations, joinedChannels, unreadChannelMessages)
}

@Composable
internal fun MessagesAction(mark: MessagesMark, onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    val description = stringResource(
        when (mark) {
            MessagesMark.ALERT -> R.string.cd_messages_alert
            MessagesMark.UNREAD -> R.string.cd_messages_unread
            MessagesMark.NONE -> R.string.messages_title
        }
    )
    Box(
        modifier = Modifier
            .size(IslandTarget)
            .pressScaleClickable(onClick = onClick, role = Role.Button)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Box {
            Icon(
                imageVector = PaperIcons.MessagesSquare,
                contentDescription = null,
                modifier = Modifier.size(HeaderIconSize),
                tint = palette.ink
            )
            // The ring in the colour of the island keeps the dot apart from the strokes it sits on.
            androidx.compose.animation.AnimatedVisibility(
                visible = mark == MessagesMark.UNREAD,
                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + scaleIn(tween(BitchatMotion.STANDARD_MS)),
                exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + scaleOut(tween(BitchatMotion.QUICK_MS)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 4.dp, y = (-4).dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .background(palette.card, CircleShape)
                        .padding(2.dp)
                        .background(palette.accentOrange, CircleShape)
                )
            }
            PaperReveal(
                visible = mark == MessagesMark.ALERT,
                modifier = Modifier.align(Alignment.TopEnd).offset(x = 7.dp, y = (-7).dp),
                style = PaperRevealStyle.Overlay
            ) { AlertMark() }
        }
    }
}

/** Bigger than the unread dot and with a `!`, so that it is not only the colour that differs. */
@Composable
private fun AlertMark() {
    val palette = LocalPaperPalette.current
    Box(
        modifier = Modifier
            .size(18.dp)
            .background(palette.card, CircleShape)
            .padding(2.dp)
            .background(palette.accentRed, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(width = 2.dp, height = 8.dp)) {
            val stroke = size.width
            drawLine(
                color = palette.onAccentRed,
                start = Offset(stroke / 2, stroke / 2),
                end = Offset(stroke / 2, size.height * 0.55f),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
            drawCircle(palette.onAccentRed, radius = stroke / 2, center = Offset(stroke / 2, size.height - stroke / 2))
        }
    }
}
