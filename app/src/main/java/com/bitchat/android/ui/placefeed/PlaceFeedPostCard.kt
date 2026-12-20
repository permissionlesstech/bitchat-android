package com.bitchat.android.ui.placefeed

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedMediaService
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedReaction
import com.bitchat.android.ui.pressScaleClickable
import com.bitchat.android.ui.rememberPressScale
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PaperType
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
 * A top-level Place Feed post, set like a Soft Paper chat card: a white card on the paper, the
 * author's name beside their identity dot, metadata as whispered mono labels, the post in the
 * reading sans, and a quiet footer of reactions and the reply count. The whole card opens the
 * thread; the author line, chips and overflow are their own targets.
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
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale = 0.985f)
    val openThread = actions.onOpenThread
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (openThread != null) Modifier.scale(scale) else Modifier)
            .paperCard(
                shape = PlaceFeedCardShape,
                // The root of an open thread floats a step above its replies.
                elevation = if (emphasized) PaperElevation.Floating else PaperElevation.Raised
            )
            .then(
                if (openThread != null) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        onClickLabel = stringResource(R.string.place_feed_open_thread),
                        onClick = openThread
                    )
                } else {
                    Modifier
                }
            )
            .padding(start = PaperSpacing.Card, end = 8.dp, top = 12.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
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

/**
 * `● name #a1b2 ✓                 12M  [⋯]` with the whispered metadata line beneath.
 *
 * [avatarSize] scales the identity dot: posts get a slightly larger dot than replies.
 */
@Composable
internal fun PlaceFeedAuthorLine(
    post: PlaceFeedPost,
    meta: PlaceFeedPostMeta,
    actions: PlaceFeedPostActions,
    nowSeconds: Long,
    avatarSize: Int
) {
    val palette = LocalBitchatPalette.current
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
                    text = "#${post.authorSuffix}",
                    style = PaperType.monoValue,
                    color = palette.inkFaint,
                    maxLines = 1
                )
                PlaceFeedTrustMark(meta.trust)
            }
            MonoLabel(
                text = relativeTimeLabel(post.createdAtSeconds, nowSeconds),
                modifier = Modifier.padding(start = 8.dp)
            )
            PlaceFeedOverflowMenu(meta = meta, actions = actions)
        }
        PlaceFeedMetaLine(
            items = postMetaItems(post = post, meta = meta, nowSeconds = nowSeconds),
            modifier = Modifier.padding(start = dotSize + 8.dp, end = 8.dp)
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
    val palette = LocalBitchatPalette.current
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
private fun PlaceFeedOverflowMenu(meta: PlaceFeedPostMeta, actions: PlaceFeedPostActions) {
    val palette = LocalBitchatPalette.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        Box(
            modifier = Modifier
                .size(40.dp)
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
                tint = palette.inkFaint,
                modifier = Modifier.size(18.dp)
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = PaperShapes.CardSmall,
            containerColor = palette.card,
            tonalElevation = 0.dp,
            shadowElevation = 8.dp,
            border = if (palette.isDark) BorderStroke(1.dp, palette.hairline) else null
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
    val palette = LocalBitchatPalette.current
    DropdownMenuItem(
        text = {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (destructive) palette.accentRed else palette.ink
            )
        },
        onClick = onClick
    )
}

/** Post text in the reading sans, then its photos. */
@Composable
internal fun PlaceFeedPostBody(
    post: PlaceFeedPost,
    autoLoadMedia: Boolean,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (post.content.isNotBlank()) {
            Text(
                text = post.content,
                style = ChatVisualTokens.MessageBodyStyle,
                color = LocalBitchatPalette.current.ink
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
            val hasReplies = meta.replyCount > 0
            Row(
                modifier = Modifier
                    .heightIn(min = 40.dp)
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
                if (hasReplies) {
                    Text(
                        text = meta.replyCount.toString(),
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
        } else if (actions.onReply != null) {
            Text(
                text = stringResource(R.string.place_feed_action_reply),
                style = MaterialTheme.typography.labelMedium,
                color = palette.inkMuted,
                modifier = Modifier
                    .clip(PlaceFeedControlShape)
                    .clickable { actions.onReply.invoke() }
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 12.dp, vertical = 11.dp)
            )
        }
    }
}

/**
 * A reaction as a small pill: sunken for everyone else's, an ink outline on white once it
 * includes the user's own.
 */
@Composable
private fun PlaceFeedReactionChip(reaction: PlaceFeedReaction, onClick: () -> Unit) {
    val palette = LocalBitchatPalette.current
    val mine = reaction.includesCurrentUser
    Row(
        modifier = Modifier
            .height(ReactionChipHeight)
            .widthIn(min = 36.dp)
            .clip(ReactionChipShape)
            .background(if (mine) palette.card else palette.sunken, ReactionChipShape)
            .then(if (mine) Modifier.border(1.5.dp, palette.ink, ReactionChipShape) else Modifier)
            .selectable(selected = mine, role = Role.Button, onClick = onClick)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)
    ) {
        Text(text = reaction.emoji, fontSize = 13.sp, maxLines = 1)
        if (reaction.count > 1) {
            Text(
                text = reaction.count.toString(),
                style = PaperType.monoLabel,
                fontWeight = FontWeight.SemiBold,
                color = if (mine) palette.ink else palette.inkMuted,
                maxLines = 1
            )
        }
    }
}

private val ReactionChipHeight = 28.dp
private val ReactionChipShape = PaperShapes.Pill

@Composable
private fun PlaceFeedAddReaction(existing: Set<String>, onPick: (String) -> Unit) {
    val palette = LocalBitchatPalette.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        Box(
            modifier = Modifier
                .size(40.dp)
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
                tint = palette.inkFaint,
                modifier = Modifier.size(18.dp)
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = palette.card,
            tonalElevation = 0.dp,
            shadowElevation = 8.dp,
            border = if (palette.isDark) BorderStroke(1.dp, palette.hairline) else null,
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

/**
 * A Blossom photo. Nothing is fetched until the user taps (or opts into auto-load in settings);
 * the download goes over Tor and is rejected unless its SHA-256 matches the post's `imeta` tag.
 */
@Composable
private fun PlaceFeedAttachment(
    attachment: NostrProtocol.MediaAttachment,
    autoLoad: Boolean
) {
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

    val shape = PaperShapes.Well
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(shape)
            .background(palette.sunken, shape)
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
                tint = palette.accentRed,
                monoSubtitle = false
            )
            requested -> CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = palette.ink,
                trackColor = Color.Transparent
            )
            else -> PhotoPlaceholderLabel(
                title = stringResource(R.string.place_feed_photo_tap_to_load),
                subtitle = attachment.sizeBytes?.let { bytes ->
                    stringResource(R.string.place_feed_photo_size_kb, (bytes + 1023) / 1024)
                },
                tint = palette.inkMuted,
                monoSubtitle = true
            )
        }
    }
}

/** Placeholder inside an unloaded photo well: glyph, sans title, and its size as a mono label. */
@Composable
private fun PhotoPlaceholderLabel(title: String, subtitle: String?, tint: Color, monoSubtitle: Boolean) {
    val palette = LocalBitchatPalette.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .background(palette.card, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_spec_eye_off),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = if (tint == palette.accentRed) palette.accentRed else palette.ink
        )
        if (subtitle != null) {
            Spacer(Modifier.height(3.dp))
            if (monoSubtitle) {
                MonoLabel(text = subtitle)
            } else {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            }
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
