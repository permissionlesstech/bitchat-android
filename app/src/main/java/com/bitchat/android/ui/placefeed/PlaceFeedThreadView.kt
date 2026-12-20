package com.bitchat.android.ui.placefeed

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatTonalButton
import com.bitchat.android.core.ui.component.polished.CircleIconButton
import com.bitchat.android.core.ui.component.polished.SectionTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.ui.theme.LocalBitchatPalette

/**
 * NIP-10 thread: the parent post as a full card, then its replies oldest-first under a muted
 * count. Replies are lighter cards with smaller avatars; a reply to a reply is indented one
 * step behind a thread rail and labelled with whom it answers. Deeper nesting is flattened to
 * that one step so the column never runs out of width on a phone.
 */
@Composable
internal fun PlaceFeedThreadView(
    root: PlaceFeedPost?,
    replies: List<PlaceFeedPost>,
    ui: PlaceFeedUi,
    draft: PlaceFeedDraft,
    replyTarget: PlaceFeedPost?,
    onReplyTargetChange: (PlaceFeedPost?) -> Unit,
    onSend: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit
) {
    val listState = rememberLazyListState()
    val repliesById = remember(replies) { replies.associateBy { it.id } }

    // Follow the conversation when *we* add to it; never yank the list for someone else's reply.
    val lastReply = replies.lastOrNull()
    LaunchedEffect(lastReply?.id) {
        if (lastReply != null && ui.metaFor(lastReply, null).isOwn) {
            listState.animateScrollToItem(replies.size + 1)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        BitchatSheetTopBar(
            onClose = onClose,
            navigationIcon = { BackIcon(onBack) },
            title = { SubViewTitle(stringResource(R.string.place_feed_thread_title)) }
        )

        if (root == null) {
            Box(modifier = Modifier
                .weight(1f)
                .fillMaxWidth()) {
                PlaceFeedNotice(
                    title = stringResource(R.string.place_feed_thread_gone_title),
                    body = stringResource(R.string.place_feed_thread_gone_body),
                    iconRes = R.drawable.ic_spec_eye_off,
                    modifier = Modifier.align(Alignment.Center),
                    action = {
                        BitchatTonalButton(
                            text = stringResource(R.string.place_feed_back_to_feed),
                            onClick = onBack,
                            icon = Icons.AutoMirrored.Filled.ArrowBack
                        )
                    }
                )
            }
            return@Column
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(
                start = PlaceFeedHorizontalPadding,
                end = PlaceFeedHorizontalPadding,
                top = 4.dp,
                bottom = 20.dp
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "root") {
                PlaceFeedPostCard(
                    post = root,
                    meta = ui.metaFor(root, null),
                    actions = ui.actionsFor(root, { onReplyTargetChange(null) }, false),
                    nowSeconds = ui.nowSeconds,
                    autoLoadMedia = ui.autoLoadMedia,
                    emphasized = true
                )
            }
            item(key = "replies_label") {
                SectionTitle(
                    text = if (replies.isEmpty()) {
                        stringResource(R.string.place_feed_thread_no_replies)
                    } else {
                        pluralStringResource(R.plurals.place_feed_reply_count, replies.size, replies.size)
                    },
                    modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 0.dp)
                )
            }
            items(replies, key = { it.id }) { reply ->
                val parent = reply.replyToEventId?.let { repliesById[it] }
                ReplyRow(
                    reply = reply,
                    parent = parent,
                    ui = ui,
                    isTarget = replyTarget?.id == reply.id,
                    onReply = { onReplyTargetChange(reply) },
                    modifier = Modifier.animateItem()
                )
            }
        }

        val target = replyTarget ?: root
        PlaceFeedComposer(
            draft = draft,
            placeholder = stringResource(R.string.place_feed_reply_placeholder),
            personaSuffix = ui.personaSuffix,
            isSending = ui.isSending,
            isMining = ui.isMining,
            onSend = onSend,
            replyingTo = "@${target.displayName}",
            onCancelReply = if (replyTarget != null) ({ onReplyTargetChange(null) }) else null
        )
    }
}

/**
 * One reply: a card with a 30.dp avatar. Nested replies sit one step in, behind a thin thread
 * rail; the reply currently being answered picks up a green rail and a soft green wash.
 */
@Composable
private fun ReplyRow(
    reply: PlaceFeedPost,
    parent: PlaceFeedPost?,
    ui: PlaceFeedUi,
    isTarget: Boolean,
    onReply: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val meta = ui.metaFor(reply, parent?.let { "@${it.shortAuthorName}" })
    val actions = ui.actionsFor(reply, onReply, false)
    val nested = parent != null

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
    ) {
        if (nested) {
            Box(
                modifier = Modifier
                    .width(ReplyIndent)
                    .fillMaxHeight(),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .padding(vertical = 6.dp)
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(
                            if (isTarget) colorScheme.primary else palette.cardDivider,
                            RoundedCornerShape(1.dp)
                        )
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .clip(PlaceFeedCardShape)
                .background(palette.card)
                .background(if (isTarget) colorScheme.primary.copy(alpha = 0.08f) else Color.Transparent)
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 2.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PlaceFeedAuthorLine(
                post = reply,
                meta = meta,
                actions = actions,
                nowSeconds = ui.nowSeconds,
                avatarSize = 30
            )
            PlaceFeedPostBody(
                post = reply,
                autoLoadMedia = ui.autoLoadMedia,
                modifier = Modifier.padding(end = 10.dp)
            )
            PlaceFeedPostFooter(
                post = reply,
                meta = meta,
                actions = actions,
                showReplyCount = false
            )
        }
    }
}

/** Width of the rail column in front of a nested reply. */
private val ReplyIndent = 22.dp

/** Back control for the sub-views: the same circular tonal disc as the sheet's close button. */
@Composable
internal fun BackIcon(onBack: () -> Unit) {
    PlaceFeedTopBarAction(
        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
        description = stringResource(R.string.place_feed_back),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        onClick = onBack,
        modifier = Modifier.padding(start = 4.dp)
    )
}

/**
 * A top-bar action: the Polished circular tonal button (32.dp disc, 44.dp target), matching
 * the sheet's [com.bitchat.android.core.ui.component.button.CloseButton].
 */
@Composable
internal fun PlaceFeedTopBarAction(
    imageVector: ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = Color.Unspecified
) {
    CircleIconButton(
        icon = imageVector,
        contentDescription = description,
        onClick = onClick,
        modifier = modifier,
        size = 32.dp,
        iconSize = 17.dp,
        containerColor = containerColor,
        contentColor = tint
    )
}

/** Sub-view title: the shared sheet title style, kept to one line. */
@Composable
internal fun SubViewTitle(title: String) {
    Text(
        text = title,
        style = PlaceFeedTitleStyle,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

/** [com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle]'s style, for titles that need more than its text-only API. */
internal val PlaceFeedTitleStyle: TextStyle
    @Composable get() = MaterialTheme.typography.titleLarge
