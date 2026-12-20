package com.bitchat.android.ui.placefeed

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.CircleIconButton
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedMediaService
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedReaction
import com.bitchat.android.ui.pressScaleClickable
import com.bitchat.android.ui.theme.BitchatMonoFontFamily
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
 * A Polished social card: solid [LocalBitchatPalette] card fill with 16.dp corners and no
 * border, an author row (gradient avatar, name, mono `#suffix`, relative time), the post in
 * bodyLarge, photos with rounded corners, and an action row of icon buttons with counts. The
 * whole card opens the thread; the author row, actions and overflow are their own targets.
 *
 * [emphasized] marks the parent post at the top of a thread: same card, a larger body.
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
    val palette = LocalBitchatPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(PlaceFeedCardShape)
            .background(palette.card)
            .then(
                if (actions.onOpenThread != null) {
                    Modifier.clickable(onClickLabel = stringResource(R.string.place_feed_open_thread)) {
                        actions.onOpenThread.invoke()
                    }
                } else {
                    Modifier
                }
            )
            .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        PlaceFeedAuthorLine(
            post = post,
            meta = meta,
            actions = actions,
            nowSeconds = nowSeconds,
            avatarSize = 40
        )
        PlaceFeedPostBody(
            post = post,
            autoLoadMedia = autoLoadMedia,
            emphasized = emphasized,
            modifier = Modifier.padding(end = 10.dp)
        )
        PlaceFeedPostFooter(
            post = post,
            meta = meta,
            actions = actions
        )
    }
}

/**
 * `[avatar] name #abcd ✓ · 12m              [⋯]` with the metadata pills beneath the name.
 * The avatar and name open the author; the overflow menu holds the rest.
 */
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
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClickLabel = stringResource(R.string.place_feed_view_author)) {
                    actions.onOpenAuthor()
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            PlaceFeedAvatar(name = post.shortAuthorName, color = tint, size = avatarSize.dp)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = post.shortAuthorName,
                        style = MaterialTheme.typography.titleSmall,
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        text = "#${post.authorSuffix}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = BitchatMonoFontFamily),
                        color = palette.textTertiary,
                        maxLines = 1
                    )
                    PlaceFeedTrustMark(meta.trust)
                    Text(
                        text = "· " + relativeTimeLabel(post.createdAtSeconds, nowSeconds),
                        style = MaterialTheme.typography.bodySmall,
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
                color = colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PlaceFeedOverflowMenu(meta: PlaceFeedPostMeta, actions: PlaceFeedPostActions) {
    val palette = LocalBitchatPalette.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        CircleIconButton(
            icon = Icons.Filled.MoreHoriz,
            contentDescription = stringResource(R.string.place_feed_more_actions),
            onClick = { expanded = true },
            size = 32.dp,
            iconSize = 20.dp,
            containerColor = Color.Transparent,
            contentColor = palette.textTertiary
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = MaterialTheme.shapes.medium
        ) {
            actions.onReply?.let { reply ->
                PlaceFeedMenuItem(
                    text = stringResource(R.string.place_feed_action_reply),
                    icon = Icons.AutoMirrored.Outlined.Reply
                ) {
                    expanded = false
                    reply()
                }
            }
            PlaceFeedMenuItem(
                text = stringResource(R.string.place_feed_view_author),
                icon = Icons.Outlined.Person
            ) {
                expanded = false
                actions.onOpenAuthor()
            }
            PlaceFeedMenuItem(
                text = stringResource(R.string.place_feed_copy_npub),
                icon = Icons.Outlined.ContentCopy
            ) {
                expanded = false
                actions.onCopyNpub()
            }
            if (meta.isOwn) {
                actions.onDelete?.let { delete ->
                    PlaceFeedMenuItem(
                        text = stringResource(R.string.place_feed_action_delete),
                        icon = Icons.Outlined.Delete,
                        destructive = true
                    ) {
                        expanded = false
                        delete()
                    }
                }
            } else {
                actions.onBlock?.let { block ->
                    PlaceFeedMenuItem(
                        text = stringResource(R.string.place_feed_action_block),
                        icon = Icons.Outlined.Block,
                        destructive = true
                    ) {
                        expanded = false
                        block()
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaceFeedMenuItem(
    text: String,
    icon: ImageVector,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    DropdownMenuItem(
        text = {
            Text(text = text, style = MaterialTheme.typography.bodyLarge, color = color)
        },
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (destructive) color else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        },
        onClick = onClick
    )
}

/** Post text plus its photos. The thread's parent post reads one step larger. */
@Composable
internal fun PlaceFeedPostBody(
    post: PlaceFeedPost,
    autoLoadMedia: Boolean,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (post.content.isNotBlank()) {
            Text(
                text = post.content,
                style = if (emphasized) {
                    MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 25.sp)
                } else {
                    MaterialTheme.typography.bodyLarge
                },
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        post.attachments.forEach { attachment ->
            PlaceFeedAttachment(attachment = attachment, autoLoad = autoLoadMedia)
        }
    }
}

/**
 * The action row: reply (with the thread's reply count), add reaction, then the reaction
 * pills. Every control is a 48.dp target around a compact visible pill.
 */
@Composable
internal fun PlaceFeedPostFooter(
    post: PlaceFeedPost,
    meta: PlaceFeedPostMeta,
    actions: PlaceFeedPostActions,
    showReplyCount: Boolean = true
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .offset(x = (-10).dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showReplyCount && actions.onOpenThread != null) {
            val hasReplies = meta.replyCount > 0
            PlaceFeedActionButton(
                onClick = actions.onOpenThread,
                onClickLabel = stringResource(R.string.place_feed_open_thread),
                iconRes = R.drawable.ic_spec_chat_bubbles,
                contentDescription = if (hasReplies) null else stringResource(R.string.place_feed_action_reply),
                label = if (hasReplies) meta.replyCount.toString() else null,
                tint = if (hasReplies) colorScheme.primary else colorScheme.onSurfaceVariant
            )
        } else if (actions.onReply != null) {
            PlaceFeedActionButton(
                onClick = actions.onReply,
                onClickLabel = stringResource(R.string.place_feed_action_reply),
                icon = Icons.AutoMirrored.Outlined.Reply,
                contentDescription = null,
                label = stringResource(R.string.place_feed_action_reply),
                tint = colorScheme.onSurfaceVariant
            )
        }
        PlaceFeedAddReaction(
            existing = meta.reactions.filter { it.includesCurrentUser }.map { it.emoji }.toSet(),
            onPick = actions.onToggleReaction,
            tint = palette.textTertiary
        )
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
        }
    }
}

/** Icon (and optional count or label) on a transparent pill that scales when pressed. */
@Composable
private fun PlaceFeedActionButton(
    onClick: () -> Unit,
    onClickLabel: String,
    contentDescription: String?,
    label: String?,
    tint: Color,
    @DrawableRes iconRes: Int? = null,
    icon: ImageVector? = null
) {
    Row(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .pressScaleClickable(onClick = onClick, onClickLabel = onClickLabel, pressedScale = 0.9f)
            .heightIn(min = 36.dp)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (iconRes != null) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(19.dp)
            )
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(19.dp)
            )
        }
        if (label != null) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = tint,
                maxLines = 1
            )
        }
    }
}

/** Borderless reaction pill: yours in a soft green, everyone else's on the neutral fill. */
@Composable
private fun PlaceFeedReactionChip(reaction: PlaceFeedReaction, onClick: () -> Unit) {
    val colorScheme = MaterialTheme.colorScheme
    val mine = reaction.includesCurrentUser
    Surface(
        selected = mine,
        onClick = onClick,
        shape = CircleShape,
        color = if (mine) colorScheme.primary.copy(alpha = 0.16f) else colorScheme.surfaceContainerHigh
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = ReactionChipHeight)
                .widthIn(min = 40.dp)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)
        ) {
            Text(text = reaction.emoji, fontSize = 15.sp, maxLines = 1)
            if (reaction.count > 1) {
                Text(
                    text = reaction.count.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (mine) colorScheme.primary else colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

private val ReactionChipHeight = 30.dp

@Composable
private fun PlaceFeedAddReaction(existing: Set<String>, onPick: (String) -> Unit, tint: Color) {
    val colorScheme = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    Box {
        PlaceFeedActionButton(
            onClick = { expanded = true },
            onClickLabel = stringResource(R.string.place_feed_action_react),
            icon = Icons.Outlined.AddReaction,
            contentDescription = stringResource(R.string.place_feed_action_react),
            label = null,
            tint = tint
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = colorScheme.surfaceContainerHigh,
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
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(
                                if (selected) colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent,
                                CircleShape
                            )
                            .pressScaleClickable(onClick = {
                                expanded = false
                                onPick(emoji)
                            }),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(text = emoji, fontSize = 22.sp)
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

    val shape = MaterialTheme.shapes.small
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(shape)
            .background(colorScheme.surfaceContainerHigh)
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
                modifier = Modifier.size(24.dp),
                strokeWidth = 2.5.dp,
                color = colorScheme.primary,
                trackColor = Color.Transparent
            )
            else -> PhotoPlaceholderLabel(
                title = stringResource(R.string.place_feed_photo_tap_to_load),
                subtitle = attachment.sizeBytes?.let { bytes ->
                    stringResource(R.string.place_feed_photo_size_kb, (bytes + 1023) / 1024)
                },
                subtitleMono = true,
                tint = palette.textTertiary
            )
        }
    }
}

@Composable
private fun PhotoPlaceholderLabel(
    title: String,
    subtitle: String?,
    tint: Color,
    subtitleMono: Boolean = false
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.padding(16.dp)
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(LocalBitchatPalette.current.card),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_spec_eye_off),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp)
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = colorScheme.onSurface,
            modifier = Modifier.padding(top = 4.dp)
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = if (subtitleMono) {
                    MaterialTheme.typography.bodySmall.copy(fontFamily = BitchatMonoFontFamily)
                } else {
                    MaterialTheme.typography.bodySmall
                },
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
