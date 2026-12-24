package com.bitchat.android.ui.placefeed

import androidx.compose.runtime.MutableState
import androidx.compose.ui.text.style.TextDirection
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.pressScaleClickable
import com.bitchat.android.util.RtlBidiHelper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

/**
 * `● name #a1b2 ✓              12 min  [⋯]` with the whispered metadata line beneath.
 *
 * [avatarSize] scales the identity dot: posts get a slightly larger dot than replies.
 */
@Composable
internal fun PlaceFeedAuthorLine(
    post: PlaceFeedPost,
    meta: PlaceFeedPostMeta,
    actions: PlaceFeedPostActions,
    nowSeconds: Long,
    avatarSize: Int,
    menu: MutableState<Boolean>
) {
    val palette = LocalPaperPalette.current
    val tint = authorTint(post, meta.isOwn)
    val dotSize = if (avatarSize >= 30) 9.dp else 8.dp

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 32.dp)
                    .clip(PaperShapes.Pill)
                    .clickable(onClickLabel = stringResource(R.string.place_feed_view_author)) {
                        actions.onOpenAuthor()
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PaperDot(color = tint, size = dotSize)
                Text(
                    text = post.shortAuthorName,
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(start = 2.dp)
                        .weight(1f, fill = false)
                )
                Text(
                    text = RtlBidiHelper.isolateLtr("#${post.authorSuffix}"),
                    style = PaperType.monoValue,
                    color = palette.inkFaint,
                    maxLines = 1
                )
                PlaceFeedTrustMark(meta.trust)
            }
            Text(
                text = relativeTimeLabel(post.createdAtSeconds, nowSeconds),
                style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                color = palette.inkFaint,
                maxLines = 1,
                modifier = Modifier.padding(start = 8.dp)
            )
            PlaceFeedOverflowMenu(post = post, meta = meta, actions = actions, menu = menu)
        }
        PlaceFeedMetaLine(
            items = postMetaItems(post = post, meta = meta, nowSeconds = nowSeconds),
            modifier = Modifier.padding(end = 8.dp)
        )
    }
}

/** The post's states, in reading order. Only urgency and the user's own posts carry a hue. */
@Composable
private fun postMetaItems(
    post: PlaceFeedPost,
    meta: PlaceFeedPostMeta,
    nowSeconds: Long
): List<PlaceFeedMetaItem> {
    val palette = LocalPaperPalette.current
    return buildList {
        meta.parentAuthor?.let { parent ->
            add(PlaceFeedMetaItem(stringResource(R.string.place_feed_replying_to_short, parent), palette.inkMuted))
        }
        if (meta.isOwn) add(PlaceFeedMetaItem(stringResource(R.string.place_feed_tag_you), palette.accentOrange))
        if (post.isUrgent) add(PlaceFeedMetaItem(stringResource(R.string.place_feed_tag_urgent), palette.accentRed))
        if (post.hasVerifiedPoW) add(PlaceFeedMetaItem(stringResource(R.string.place_feed_tag_pow, post.powDifficulty)))
        if (post.isTeleported) add(PlaceFeedMetaItem(stringResource(R.string.place_feed_tag_teleported)))
        post.expiresAtSeconds?.let { expiresAt ->
            add(
                PlaceFeedMetaItem(
                    stringResource(R.string.place_feed_tag_fades, remainingLabel(expiresAt, nowSeconds))
                )
            )
        }
    }
}

@Composable
private fun PlaceFeedOverflowMenu(
    post: PlaceFeedPost,
    meta: PlaceFeedPostMeta,
    actions: PlaceFeedPostActions,
    menu: MutableState<Boolean>
) {
    val palette = LocalPaperPalette.current
    var expanded by menu
    Box {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .pressScaleClickable(
                    onClick = { expanded = true },
                    onClickLabel = stringResource(R.string.place_feed_more_actions)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = PaperIcons.Ellipsis,
                contentDescription = stringResource(R.string.place_feed_more_actions),
                tint = palette.inkFaint,
                modifier = Modifier.size(18.dp)
            )
        }
        PaperDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            actions = listOfNotNull(
                actions.onReply?.let {
                    PaperMenuAction(stringResource(R.string.place_feed_action_reply), PaperIcons.Reply, onClick = it)
                },
                if (post.content.isNotBlank()) {
                    PaperMenuAction(
                        title = stringResource(R.string.place_feed_copy_text),
                        icon = PaperIcons.Copy,
                        onClick = actions.onCopyText
                    )
                } else {
                    null
                },
                PaperMenuAction(
                    title = stringResource(R.string.place_feed_view_author),
                    icon = PaperIcons.User,
                    onClick = actions.onOpenAuthor
                ),
                PaperMenuAction(
                    title = stringResource(R.string.place_feed_copy_npub),
                    icon = PaperIcons.Fingerprint,
                    onClick = actions.onCopyNpub
                ),
                if (meta.isOwn) {
                    actions.onDelete?.let {
                        PaperMenuAction(
                            stringResource(R.string.place_feed_action_delete), PaperIcons.Trash, true, onClick = it
                        )
                    }
                } else {
                    actions.onBlock?.let {
                        PaperMenuAction(
                            stringResource(R.string.place_feed_action_block), PaperIcons.Ban, true, onClick = it
                        )
                    }
                }
            )
        )
    }
}
