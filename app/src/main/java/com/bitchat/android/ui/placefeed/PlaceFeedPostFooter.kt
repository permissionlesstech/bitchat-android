package com.bitchat.android.ui.placefeed

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.offset
import com.bitchat.android.core.ui.pressScaleClickable
import com.bitchat.android.ui.reactions.ReactionChip
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRevealEach
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

/** Reaction chips, the add-reaction control, and the reply count. */
@Composable
internal fun PlaceFeedPostFooter(
    post: PlaceFeedPost,
    meta: PlaceFeedPostMeta,
    actions: PlaceFeedPostActions,
    showReplyCount: Boolean = true
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PaperRevealEach(
                items = meta.reactions,
                itemKey = { it.emoji },
                style = PaperRevealStyle.Inline,
                container = { chips -> Row(verticalAlignment = Alignment.CenterVertically) { chips() } }
            ) { reaction ->
                ReactionChip(
                    emoji = reaction.emoji,
                    count = reaction.count,
                    isMine = reaction.includesCurrentUser,
                    onToggle = { actions.onToggleReaction(reaction.emoji) },
                    modifier = Modifier.padding(end = 6.dp),
                    onCard = true
                )
            }
            // With no chips before it, its glyph starts on the card's text edge.
            val inset = animateDpAsState(
                targetValue = if (meta.reactions.isEmpty()) -AddReactionGlyphInset else 0.dp,
                animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                label = "addReactionInset"
            )
            PlaceFeedAddReaction(
                existing = meta.reactions.filter { it.includesCurrentUser }.map { it.emoji }.toSet(),
                onPick = actions.onToggleReaction,
                modifier = Modifier.offset { IntOffset(inset.value.roundToPx(), 0) }
            )
        }
        if (showReplyCount && actions.onOpenThread != null) {
            val hasReplies = meta.replyCount > 0
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(PlaceFeedControlShape)
                    .clickable(onClickLabel = stringResource(R.string.place_feed_open_thread)) {
                        actions.onOpenThread.invoke()
                    }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_spec_chat_bubbles),
                    contentDescription = null,
                    tint = if (hasReplies) palette.ink else palette.inkFaint,
                    modifier = Modifier.size(15.dp)
                )
                PaperSwap(meta.replyCount, contentKey = { it > 0 }) { count ->
                    if (count > 0) {
                        Text(
                            text = count.toString(),
                            style = PaperType.monoValue,
                            fontWeight = FontWeight.Medium,
                            color = palette.ink
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.place_feed_action_reply),
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.inkMuted
                        )
                    }
                }
            }
        } else if (actions.onReply != null) {
            Text(
                text = stringResource(R.string.place_feed_action_reply),
                style = MaterialTheme.typography.labelMedium,
                color = palette.inkMuted,
                modifier = Modifier
                    .clip(PlaceFeedControlShape)
                    .clickable { actions.onReply.invoke() }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 12.dp, vertical = 15.dp)
            )
        }
    }
}

/** Space between the add-reaction button's edge and its glyph. */
private val AddReactionGlyphInset = (48.dp - 18.dp) / 2

@Composable
private fun PlaceFeedAddReaction(
    existing: Set<String>,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .pressScaleClickable(
                    onClick = { expanded = true },
                    onClickLabel = stringResource(R.string.place_feed_action_react),
                    pressedScale = 0.9f
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = PaperIcons.SmilePlus,
                contentDescription = stringResource(R.string.place_feed_action_react),
                tint = palette.inkFaint,
                modifier = Modifier.size(18.dp)
            )
        }
        PaperDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = PlaceFeedPillShape
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp)
            ) {
                MessageReactionCodec.QUICK_REACTIONS.forEach { emoji ->
                    val selected = emoji in existing
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(if (selected) palette.sunken else palette.card, CircleShape)
                            .pressScaleClickable(onClick = {
                                expanded = false
                                onPick(emoji)
                            }),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(text = emoji, fontSize = 20.sp)
                    }
                }
            }
        }
    }
}
