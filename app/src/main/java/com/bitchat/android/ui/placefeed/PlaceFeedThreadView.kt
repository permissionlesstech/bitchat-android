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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.ui.HeaderIconSize
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalBitchatPalette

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
    onReplyTargetChange: (PlaceFeedPost?) -> Unit,
    onSend: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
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
                bottom = 16.dp
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp)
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
                Text(
                    text = if (replies.isEmpty()) {
                        stringResource(R.string.place_feed_thread_no_replies)
                    } else {
                        pluralStringResource(R.plurals.place_feed_reply_count, replies.size, replies.size)
                    }.uppercase(),
                    fontFamily = BitchatFontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.8.sp,
                    color = palette.textTertiary,
                    modifier = Modifier.padding(start = 4.dp, top = 18.dp, bottom = 6.dp)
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
    val meta = ui.metaFor(reply, parent?.let { "@${it.shortAuthorName}" })
    val actions = ui.actionsFor(reply, onReply, false)
    val railColor = if (isTarget) colorScheme.primary else colorScheme.outlineVariant

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(start = if (parent != null) 22.dp else 6.dp)
            .background(
                if (isTarget) colorScheme.primary.copy(alpha = 0.06f) else colorScheme.background,
                RoundedCornerShape(12.dp)
            )
    ) {
        Box(
            modifier = Modifier
                .padding(vertical = 6.dp)
                .width(2.dp)
                .fillMaxHeight()
                .background(railColor, RoundedCornerShape(1.dp))
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp, top = 8.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PlaceFeedAuthorLine(
                post = reply,
                meta = meta,
                actions = actions,
                nowSeconds = ui.nowSeconds,
                avatarSize = 24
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

/** Back arrow for the sub-views: same 44.dp ripple target and glyph size as the header's actions. */
@Composable
internal fun BackIcon(onBack: () -> Unit) {
    PlaceFeedTopBarAction(
        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
        description = stringResource(R.string.place_feed_back),
        tint = MaterialTheme.colorScheme.onSurface,
        onClick = onBack
    )
}

/**
 * A top-bar action: 44.dp ripple target with a [HeaderIconSize] glyph, the geometry of the shared
 * [com.bitchat.android.core.ui.component.button.CloseButton] and the network sheet's actions.
 */
@Composable
internal fun PlaceFeedTopBarAction(
    imageVector: ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick, modifier = Modifier.size(44.dp)) {
        Icon(
            imageVector = imageVector,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(HeaderIconSize)
        )
    }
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
    @Composable get() = MaterialTheme.typography.titleMedium.copy(
        fontWeight = FontWeight.Bold,
        fontFamily = BitchatFontFamily
    )
