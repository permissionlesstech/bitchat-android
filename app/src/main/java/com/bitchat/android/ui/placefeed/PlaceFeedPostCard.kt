package com.bitchat.android.ui.placefeed

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedMediaService
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedReaction
import com.bitchat.android.ui.pressScaleClickable
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalBitchatPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Everything a card needs to know about a post beyond the post itself. */
internal data class PlaceFeedPostMeta(
    val isOwn: Boolean,
    val trust: PlaceFeedAuthorTrust,
    val replyCount: Int,
    val reactions: List<PlaceFeedReaction>,
    val parentAuthor: String? = null
)

/** Every action a card can raise; a null callback hides the matching affordance. */
internal class PlaceFeedPostActions(
    val onOpenThread: (() -> Unit)?,
    val onReply: (() -> Unit)?,
    val onOpenAuthor: () -> Unit,
    val onToggleReaction: (String) -> Unit,
    val onDelete: (() -> Unit)?,
    val onBlock: (() -> Unit)?,
    val onCopyNpub: () -> Unit
)

/**
 * A top-level Place Feed post.
 *
 * Terminal-editorial: Geist Mono throughout, author line in the author's hue, metadata as small
 * uppercase tags, reactions and the reply count on one quiet footer line. The whole card opens
 * the thread; the author line, chips and overflow are their own targets.
 */
@Composable
internal fun PlaceFeedPostCard(
    post: PlaceFeedPost,
    meta: PlaceFeedPostMeta,
    actions: PlaceFeedPostActions,
    nowSeconds: Long,
    autoLoadMedia: Boolean,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(PlaceFeedCardShape)
            .then(
                if (actions.onOpenThread != null) {
                    Modifier.clickable(onClickLabel = stringResource(R.string.place_feed_open_thread)) {
                        actions.onOpenThread.invoke()
                    }
                } else {
                    Modifier
                }
            ),
        shape = PlaceFeedCardShape,
        color = colorScheme.surface,
        border = if (emphasized) BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.35f)) else null
    ) {
        Column(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PlaceFeedAuthorLine(
                post = post,
                meta = meta,
                actions = actions,
                nowSeconds = nowSeconds,
                avatarSize = 30
            )
            PlaceFeedPostBody(
                post = post,
                autoLoadMedia = autoLoadMedia,
                modifier = Modifier.padding(end = 8.dp)
            )
            PlaceFeedPostFooter(
                post = post,
                meta = meta,
                actions = actions
            )
        }
    }
}

/** `[avatar] @name #suffix ✓ · 12m              [⋯]` plus the metadata tags beneath. */
@Composable
internal fun PlaceFeedAuthorLine(
    post: PlaceFeedPost,
    meta: PlaceFeedPostMeta,
    actions: PlaceFeedPostActions,
    nowSeconds: Long,
    avatarSize: Int
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val tint = authorTint(post, meta.isOwn)

    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClickLabel = stringResource(R.string.place_feed_view_author)) {
                    actions.onOpenAuthor()
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            PlaceFeedAvatar(name = post.shortAuthorName, color = tint, size = avatarSize.dp)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "@${post.shortAuthorName}",
                        style = ChatVisualTokens.SenderStyle,
                        fontSize = 13.sp,
                        color = tint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        text = "#${post.authorSuffix}",
                        fontFamily = BitchatFontFamily,
                        fontSize = 11.sp,
                        color = tint.copy(alpha = ChatVisualTokens.SenderSuffixAlpha),
                        maxLines = 1
                    )
                    PlaceFeedTrustMark(meta.trust)
                    Text(
                        text = "· " + relativeTimeLabel(post.createdAtSeconds, nowSeconds),
                        fontFamily = BitchatFontFamily,
                        fontSize = 11.sp,
                        color = palette.textTertiary,
                        maxLines = 1
                    )
                }
                PlaceFeedTagRow(post = post, meta = meta, nowSeconds = nowSeconds)
            }
        }
        PlaceFeedOverflowMenu(meta = meta, actions = actions)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaceFeedTagRow(post: PlaceFeedPost, meta: PlaceFeedPostMeta, nowSeconds: Long) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val showParent = meta.parentAuthor != null
    val hasTags = post.isUrgent || post.hasVerifiedPoW || post.isTeleported ||
        post.expiresAtSeconds != null || meta.isOwn || showParent
    if (!hasTags) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (showParent) {
            PlaceFeedTag(
                text = stringResource(R.string.place_feed_replying_to_short, meta.parentAuthor.orEmpty()),
                color = colorScheme.onSurfaceVariant
            )
        }
        if (meta.isOwn) {
            PlaceFeedTag(text = stringResource(R.string.place_feed_tag_you), color = palette.accentOrange)
        }
        if (post.isUrgent) {
            PlaceFeedTag(text = stringResource(R.string.place_feed_tag_urgent), color = colorScheme.error)
        }
        if (post.hasVerifiedPoW) {
            PlaceFeedTag(
                text = stringResource(R.string.place_feed_tag_pow, post.powDifficulty),
                color = colorScheme.primary
            )
        }
        if (post.isTeleported) {
            PlaceFeedTag(text = stringResource(R.string.place_feed_tag_teleported), color = palette.accentPurple)
        }
        post.expiresAtSeconds?.let { expiresAt ->
            PlaceFeedTag(
                text = stringResource(R.string.place_feed_tag_fades, remainingLabel(expiresAt, nowSeconds)),
                color = colorScheme.secondary
            )
        }
    }
}

@Composable
private fun PlaceFeedOverflowMenu(meta: PlaceFeedPostMeta, actions: PlaceFeedPostActions) {
    val colorScheme = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    Box {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .pressScaleClickable(
                    onClick = { expanded = true },
                    onClickLabel = stringResource(R.string.place_feed_more_actions)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.MoreHoriz,
                contentDescription = stringResource(R.string.place_feed_more_actions),
                tint = LocalBitchatPalette.current.textTertiary,
                modifier = Modifier.size(18.dp)
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = colorScheme.surface
        ) {
            actions.onReply?.let { reply ->
                PlaceFeedMenuItem(stringResource(R.string.place_feed_action_reply)) {
                    expanded = false
                    reply()
                }
            }
            PlaceFeedMenuItem(stringResource(R.string.place_feed_view_author)) {
                expanded = false
                actions.onOpenAuthor()
            }
            PlaceFeedMenuItem(stringResource(R.string.place_feed_copy_npub)) {
                expanded = false
                actions.onCopyNpub()
            }
            if (meta.isOwn) {
                actions.onDelete?.let { delete ->
                    PlaceFeedMenuItem(stringResource(R.string.place_feed_action_delete), destructive = true) {
                        expanded = false
                        delete()
                    }
                }
            } else {
                actions.onBlock?.let { block ->
                    PlaceFeedMenuItem(stringResource(R.string.place_feed_action_block), destructive = true) {
                        expanded = false
                        block()
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaceFeedMenuItem(text: String, destructive: Boolean = false, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Text(
                text = text,
                fontFamily = BitchatFontFamily,
                fontSize = 13.sp,
                color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            )
        },
        onClick = onClick
    )
}

/** Post text plus its photos. */
@Composable
internal fun PlaceFeedPostBody(
    post: PlaceFeedPost,
    autoLoadMedia: Boolean,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (post.content.isNotBlank()) {
            Text(
                text = post.content,
                style = ChatVisualTokens.MessageBodyStyle,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        post.attachments.forEach { attachment ->
            PlaceFeedAttachment(attachment = attachment, autoLoad = autoLoadMedia)
        }
    }
}

/** Reaction chips, the add-reaction control, and the reply count. */
@Composable
internal fun PlaceFeedPostFooter(
    post: PlaceFeedPost,
    meta: PlaceFeedPostMeta,
    actions: PlaceFeedPostActions,
    showReplyCount: Boolean = true
) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            meta.reactions.forEach { reaction ->
                PlaceFeedReactionChip(
                    reaction = reaction,
                    onClick = { actions.onToggleReaction(reaction.emoji) }
                )
            }
            PlaceFeedAddReaction(
                existing = meta.reactions.filter { it.includesCurrentUser }.map { it.emoji }.toSet(),
                onPick = actions.onToggleReaction
            )
        }
        if (showReplyCount && actions.onOpenThread != null) {
            Row(
                modifier = Modifier
                    .height(32.dp)
                    .clip(PlaceFeedControlShape)
                    .clickable(onClickLabel = stringResource(R.string.place_feed_open_thread)) {
                        actions.onOpenThread.invoke()
                    }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_spec_chat_bubbles),
                    contentDescription = null,
                    tint = if (meta.replyCount > 0) MaterialTheme.colorScheme.primary else palette.textTertiary,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = if (meta.replyCount > 0) {
                        meta.replyCount.toString()
                    } else {
                        stringResource(R.string.place_feed_action_reply)
                    },
                    fontFamily = BitchatFontFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (meta.replyCount > 0) MaterialTheme.colorScheme.primary else palette.textTertiary
                )
            }
        } else if (actions.onReply != null) {
            Text(
                text = stringResource(R.string.place_feed_action_reply),
                fontFamily = BitchatFontFamily,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(PlaceFeedControlShape)
                    .clickable { actions.onReply.invoke() }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }
    }
}

/** Identical to the chat's reaction chips, so a reaction looks the same wherever it appears. */
@Composable
private fun PlaceFeedReactionChip(reaction: PlaceFeedReaction, onClick: () -> Unit) {
    val colorScheme = MaterialTheme.colorScheme
    val mine = reaction.includesCurrentUser
    Surface(
        selected = mine,
        onClick = onClick,
        shape = ReactionChipShape,
        color = if (mine) colorScheme.primaryContainer else colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, if (mine) colorScheme.primary else colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .height(ReactionChipHeight)
                .widthIn(min = 34.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)
        ) {
            Text(text = reaction.emoji, fontSize = 13.sp, maxLines = 1)
            if (reaction.count > 1) {
                Text(
                    text = reaction.count.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (mine) colorScheme.primary else colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

private val ReactionChipHeight = 26.dp
private val ReactionChipShape = RoundedCornerShape(13.dp)

@Composable
private fun PlaceFeedAddReaction(existing: Set<String>, onPick: (String) -> Unit) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .pressScaleClickable(
                    onClick = { expanded = true },
                    onClickLabel = stringResource(R.string.place_feed_action_react),
                    pressedScale = 0.9f
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.AddReaction,
                contentDescription = stringResource(R.string.place_feed_action_react),
                tint = palette.textTertiary,
                modifier = Modifier.size(18.dp)
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = colorScheme.surface,
            shape = PlaceFeedPillShape
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                MessageReactionCodec.QUICK_REACTIONS.forEach { emoji ->
                    val selected = emoji in existing
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(
                                if (selected) colorScheme.primary.copy(alpha = 0.16f) else colorScheme.surface,
                                CircleShape
                            )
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

/**
 * A Blossom photo. Nothing is fetched until the user taps (or opts into auto-load in settings);
 * the download goes over Tor and is rejected unless its SHA-256 matches the post's `imeta` tag.
 */
@Composable
private fun PlaceFeedAttachment(
    attachment: NostrProtocol.MediaAttachment,
    autoLoad: Boolean
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val aspect = remember(attachment.dimensions) { aspectRatioOf(attachment.dimensions) }
    var requested by remember(attachment.id) {
        mutableStateOf(autoLoad || PlaceFeedMediaService.getCachedBytes(attachment.sha256Hex) != null)
    }
    var bitmap by remember(attachment.id) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(attachment.id) { mutableStateOf(false) }
    var attempt by remember(attachment.id) { mutableIntStateOf(0) }

    LaunchedEffect(attachment.id, requested, attempt, autoLoad) {
        if (!requested && autoLoad) requested = true
        if (!requested || bitmap != null) return@LaunchedEffect
        failed = false
        bitmap = runCatching {
            val bytes = PlaceFeedMediaService.downloadAttachment(attachment)
            withContext(Dispatchers.Default) { decodeSampled(bytes, maxDimension = 1280) }
        }.getOrNull()
        failed = bitmap == null
    }

    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(shape)
            .background(colorScheme.surfaceVariant, shape)
            .then(
                if (bitmap == null && (!requested || failed)) {
                    Modifier.clickable(onClickLabel = stringResource(R.string.place_feed_photo_load)) {
                        if (failed) attempt++ else requested = true
                    }
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        val loaded = bitmap
        when {
            loaded != null -> Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = stringResource(R.string.place_feed_photo),
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize()
            )
            failed -> PhotoPlaceholderLabel(
                title = stringResource(R.string.place_feed_photo_failed),
                subtitle = stringResource(R.string.place_feed_photo_retry),
                tint = colorScheme.error
            )
            requested -> CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = colorScheme.primary
            )
            else -> PhotoPlaceholderLabel(
                title = stringResource(R.string.place_feed_photo_tap_to_load),
                subtitle = attachment.sizeBytes?.let { bytes ->
                    stringResource(R.string.place_feed_photo_size_kb, (bytes + 1023) / 1024)
                },
                tint = palette.textTertiary
            )
        }
    }
}

@Composable
private fun PhotoPlaceholderLabel(title: String, subtitle: String?, tint: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
            painter = painterResource(R.drawable.ic_spec_eye_off),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = title,
            fontFamily = BitchatFontFamily,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (subtitle != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontFamily = BitchatFontFamily,
                fontSize = 11.sp,
                color = LocalBitchatPalette.current.textTertiary
            )
        }
    }
}

private const val DEFAULT_IMAGE_ASPECT = 4f / 3f
private const val MAX_IMAGE_DIMENSION = 100_000

/**
 * Aspect ratio from an untrusted remote `dim` value ("WxH"). Only plain
 * positive integers in 1..[MAX_IMAGE_DIMENSION] are accepted; anything else
 * (exponents, signs, decimals, NaN/Infinity, extra parts) falls back to the
 * default so `Modifier.aspectRatio` never receives a non-finite value.
 */
private fun aspectRatioOf(dimensions: String?): Float {
    val parts = dimensions?.trim()?.lowercase()?.split('x') ?: return DEFAULT_IMAGE_ASPECT
    if (parts.size != 2) return DEFAULT_IMAGE_ASPECT
    val w = parseImageDimension(parts[0]) ?: return DEFAULT_IMAGE_ASPECT
    val h = parseImageDimension(parts[1]) ?: return DEFAULT_IMAGE_ASPECT
    val ratio = w.toFloat() / h.toFloat()
    if (!ratio.isFinite() || ratio <= 0f) return DEFAULT_IMAGE_ASPECT
    return ratio.coerceIn(0.75f, 1.9f)
}

private fun parseImageDimension(raw: String): Int? {
    if (raw.isEmpty() || raw.length > 6 || !raw.all { it in '0'..'9' }) return null
    return raw.toIntOrNull()?.takeIf { it in 1..MAX_IMAGE_DIMENSION }
}

private fun decodeSampled(bytes: ByteArray, maxDimension: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDimension) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}
