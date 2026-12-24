package com.bitchat.android.ui.placefeed

import com.bitchat.android.core.ui.component.paper.onHoldAnywhere
import androidx.compose.runtime.mutableStateOf
import com.bitchat.android.nostr.placefeed.PlaceFeedDraft
import com.bitchat.android.nostr.placefeed.PlaceFeedError
import androidx.compose.ui.zIndex
import com.bitchat.android.core.ui.component.sheet.rememberTopBarAlpha
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperRuleLabel
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.ui.chat.HeaderIconSize
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

/**
 * NIP-10 thread: the root post, then its replies oldest-first. A reply to a reply is indented
 * one step and labelled with whom it answers; deeper nesting is flattened to that one step so
 * the column never runs out of width on a phone.
 */
@Composable
internal fun PlaceFeedThreadView(
    root: PlaceFeedPost?,
    replies: List<PlaceFeedPost>,
    ui: PlaceFeedUi,
    draft: PlaceFeedDraft,
    replyTarget: PlaceFeedPost?,
    error: PlaceFeedError?,
    onDismissError: () -> Unit,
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
            backgroundAlpha = rememberTopBarAlpha(listState),
            modifier = Modifier.zIndex(1f),
            onClose = onClose,
            navigationIcon = { BackIcon(onBack) },
            title = { SubViewTitle(stringResource(R.string.place_feed_thread_title)) }
        )

        if (root == null) {
            Box(modifier = Modifier
                .weight(1f)
                .fillMaxWidth()) {
                PaperEmptyState(
                    iconRes = R.drawable.ic_spec_eye_off,
                    title = stringResource(R.string.place_feed_thread_gone_title),
                    body = stringResource(R.string.place_feed_thread_gone_body),
                    modifier = Modifier.align(Alignment.Center),
                    action = { TextAction(stringResource(R.string.place_feed_back_to_feed), onBack) }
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
                top = 8.dp,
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
                // A rule between the post and its conversation, counting the replies.
                PaperRuleLabel(
                    text = if (replies.isEmpty()) {
                        stringResource(R.string.place_feed_thread_no_replies)
                    } else {
                        pluralStringResource(R.plurals.place_feed_reply_count, replies.size, replies.size)
                    },
                    modifier = Modifier.padding(top = 14.dp, bottom = 6.dp)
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
            isSending = ui.isSending,
            isMining = ui.isMining,
            onSend = onSend,
            error = error,
            onDismissError = onDismissError,
            replyingTo = "@${target.displayName}",
            onCancelReply = if (replyTarget != null) ({ onReplyTargetChange(null) }) else null
        )
    }
}

/**
 * One reply as a smaller white card. A reply to a reply steps in once, with a hairline rail in
 * the parent author's hue so the conversation's shape reads at a glance; the reply being answered
 * is outlined in ink.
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
    val palette = LocalPaperPalette.current
    val meta = ui.metaFor(reply, parent?.let { "@${it.shortAuthorName}" })
    val actions = ui.actionsFor(reply, onReply, false)
    val menu = remember { mutableStateOf(false) }
    val parentTint = parent?.let { authorTint(it, ui.metaFor(it, null).isOwn) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
    ) {
        if (parentTint != null) {
            Box(
                modifier = Modifier
                    .padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 6.dp)
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(parentTint.copy(alpha = 0.55f), RoundedCornerShape(1.dp))
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .paperCard(shape = PaperShapes.CardSmall)
                .then(
                    if (isTarget) Modifier.border(1.5.dp, palette.ink, PaperShapes.CardSmall) else Modifier
                )
                .onHoldAnywhere(stringResource(R.string.place_feed_more_actions)) { menu.value = true }
                .padding(start = 14.dp, end = 6.dp, top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PlaceFeedAuthorLine(
                post = reply,
                meta = meta,
                actions = actions,
                nowSeconds = ui.nowSeconds,
                avatarSize = 24,
                menu = menu
            )
            PlaceFeedPostBody(
                post = reply,
                autoLoadMedia = ui.autoLoadMedia,
                onOpenPhoto = actions.onOpenPhoto,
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

/** Back arrow for the sub-views: identical to [BitchatSheetTopBar]'s page back button. */
@Composable
internal fun BackIcon(onBack: () -> Unit) {
    BackButton(
        onClick = onBack,
        modifier = Modifier.padding(start = 8.dp, end = 2.dp)
    )
}

/**
 * A top-bar action: the Soft Paper icon button (a 40.dp paper circle with a [HeaderIconSize]
 * glyph inside a 48.dp touch target). [active] turns it to solid ink, for a mode that is on.
 */
@Composable
internal fun PlaceFeedTopBarAction(
    imageVector: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false
) {
    PaperIconButton(
        icon = imageVector,
        contentDescription = description,
        onClick = onClick,
        modifier = modifier,
        iconSize = HeaderIconSize,
        filled = active
    )
}

/** Sub-view title: the shared sheet title style, kept to one line. */
@Composable
internal fun SubViewTitle(title: String) {
    Text(
        text = title,
        style = PlaceFeedTitleStyle,
        color = LocalPaperPalette.current.ink,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

/** [com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle]'s style, for titles that need more than its text-only API. */
internal val PlaceFeedTitleStyle: TextStyle
    get() = PaperType.title
