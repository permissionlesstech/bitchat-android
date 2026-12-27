package com.bitchat.android.ui.placefeed

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import com.bitchat.android.ui.media.PhotoCaption
import com.bitchat.android.ui.media.ViewerPhoto
import com.bitchat.android.ui.splitTrailingUrlPunctuation
import com.bitchat.android.ui.openMessageUrl
import com.bitchat.android.ui.MessageSpecialParser
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalContext
import com.bitchat.android.core.ui.component.paper.onHoldAnywhere
import androidx.compose.runtime.MutableState
import androidx.compose.ui.text.style.TextDirection
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import androidx.compose.foundation.layout.offset
import com.bitchat.android.ui.reactions.ReactionChip
import com.bitchat.android.util.RtlBidiHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealEach
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedMediaService
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedReaction
import com.bitchat.android.ui.pressScaleClickable
import com.bitchat.android.ui.rememberPressScale
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalPaperPalette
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
    val onCopyText: () -> Unit,
    val onCopyNpub: () -> Unit,
    val onOpenPhoto: (PlaceFeedPhoto) -> Unit
)

/**
 * A top-level Place Feed post, set like a Soft Paper chat card: a white card on the paper, the
 * author's name beside their identity dot, metadata as whispered mono labels, the post in the
 * reading sans, and a quiet footer of reactions and the reply count. The whole card opens the
 * thread, and its menu when held; the author line, links, photos, chips and overflow are their own
 * targets.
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
    val menu = remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (openThread != null) Modifier.scale(scale) else Modifier)
            .paperCard(
                shape = PlaceFeedCardShape,
                // The root of an open thread floats a step above its replies.
                elevation = if (emphasized) PaperElevation.Floating else PaperElevation.Raised
            )
            .onHoldAnywhere(stringResource(R.string.place_feed_more_actions)) { menu.value = true }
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
            .padding(start = PaperSpacing.Card, end = 8.dp, top = 8.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        PlaceFeedAuthorLine(
            post = post,
            meta = meta,
            actions = actions,
            nowSeconds = nowSeconds,
            avatarSize = 30,
            menu = menu
        )
        PlaceFeedPostBody(
            post = post,
            autoLoadMedia = autoLoadMedia,
            onOpenPhoto = actions.onOpenPhoto,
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

    Column {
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = RtlBidiHelper.isolateLtr("#${post.authorSuffix}"),
                        style = PaperType.monoValue,
                        color = palette.inkFaint,
                        maxLines = 1
                    )
                    PlaceFeedTrustMark(meta.trust)
                }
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
        PaperReveal(postMetaItems(post, meta, nowSeconds).takeIf { it.isNotEmpty() }) { items ->
            PlaceFeedMetaLine(items = items, modifier = Modifier.padding(end = 8.dp, top = 2.dp))
        }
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
    PostMenuButton(
        menu = menu,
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

/** The "⋯" at the end of a post's first line, and its menu. Both open through [menu]. */
@Composable
internal fun PostMenuButton(menu: MutableState<Boolean>, actions: List<PaperMenuAction>) {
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
            actions = actions
        )
    }
}

/** Post text in the reading sans with its links, then its photos. */
@Composable
internal fun PlaceFeedPostBody(
    post: PlaceFeedPost,
    autoLoadMedia: Boolean,
    onOpenPhoto: (PlaceFeedPhoto) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (post.content.isNotBlank()) {
            val context = LocalContext.current
            val palette = LocalPaperPalette.current
            val text = remember(post.content, palette.link, context) {
                postTextWithLinks(post.content, palette.link) { openMessageUrl(context, it) }
            }
            Text(
                text = text,
                style = ChatVisualTokens.MessageBodyStyle,
                color = palette.ink
            )
        }
        post.attachments.forEach { attachment ->
            PlaceFeedAttachment(
                attachment = attachment,
                autoLoad = autoLoadMedia,
                onOpen = onOpenPhoto
            )
        }
    }
}

/**
 * [content] with every web address as a link, styled as in the chats. Taps beside a link still
 * reach the card.
 */
internal fun postTextWithLinks(content: String, linkColor: Color, onOpen: (String) -> Unit): AnnotatedString =
    buildAnnotatedString {
        val styles = TextLinkStyles(
            SpanStyle(color = linkColor, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline)
        )
        var end = 0
        MessageSpecialParser.findUrls(content).forEach { match ->
            val url = splitTrailingUrlPunctuation(match.url).first
            if (match.start < end || url.isEmpty()) return@forEach
            append(content, end, match.start)
            withLink(LinkAnnotation.Clickable(url, styles) { onOpen(url) }) {
                append(RtlBidiHelper.isolateLtr(url))
            }
            end = match.start + url.length
        }
        append(content, end, content.length)
    }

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

/** What the well of a photo shows. */
private enum class PhotoStage { OFFER, LOADING, LOADED, FAILED }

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

/**
 * A Blossom photo. Nothing is fetched until the user taps (or opts into auto-load in settings);
 * the download goes over Tor and is rejected unless its SHA-256 matches the post's `imeta` tag.
 * The card shows a crop; once loaded, a tap shows the whole photo.
 */
@Composable
private fun PlaceFeedAttachment(
    attachment: NostrProtocol.MediaAttachment,
    autoLoad: Boolean,
    onOpen: (PlaceFeedPhoto) -> Unit
) {
    val palette = LocalPaperPalette.current
    val aspect = remember(attachment.dimensions) { aspectRatioOf(attachment.dimensions) }
    var requested by remember(attachment.id) {
        mutableStateOf(autoLoad || PlaceFeedMediaService.getCachedBytes(attachment.sha256Hex) != null)
    }
    var bitmap by remember(attachment.id) { mutableStateOf<Bitmap?>(null) }
    var photo by remember(attachment.id) { mutableStateOf<PlaceFeedPhoto?>(null) }
    var failed by remember(attachment.id) { mutableStateOf(false) }
    var attempt by remember(attachment.id) { mutableIntStateOf(0) }

    LaunchedEffect(attachment.id, requested, attempt, autoLoad) {
        if (!requested && autoLoad) requested = true
        if (!requested || bitmap != null) return@LaunchedEffect
        failed = false
        bitmap = try {
            val bytes = PlaceFeedMediaService.downloadAttachment(attachment)
            photo = PlaceFeedPhoto(attachment, bytes)
            withContext(Dispatchers.Default) { decodeSampled(bytes, maxDimension = 1280) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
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
                when {
                    bitmap != null -> Modifier.clickable(
                        onClickLabel = stringResource(R.string.place_feed_photo_open),
                        onClick = { photo?.let(onOpen) }
                    )
                    !requested || failed -> Modifier.clickable(
                        onClickLabel = stringResource(R.string.place_feed_photo_load)
                    ) {
                        if (failed) attempt++ else requested = true
                    }
                    else -> Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        val stage = when {
            bitmap != null -> PhotoStage.LOADED
            failed -> PhotoStage.FAILED
            requested -> PhotoStage.LOADING
            else -> PhotoStage.OFFER
        }
        PaperSwap(stage, modifier = Modifier.matchParentSize()) { shown ->
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when (shown) {
                    PhotoStage.LOADED -> bitmap?.let { loaded ->
                        Image(
                            bitmap = loaded.asImageBitmap(),
                            contentDescription = stringResource(R.string.place_feed_photo),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize()
                        )
                    }
                    PhotoStage.FAILED -> PhotoPlaceholderLabel(
                        title = stringResource(R.string.place_feed_photo_failed),
                        subtitle = stringResource(R.string.place_feed_photo_retry),
                        tint = palette.accentRed,
                        monoSubtitle = false
                    )
                    PhotoStage.LOADING -> CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = palette.ink,
                        trackColor = Color.Transparent
                    )
                    PhotoStage.OFFER -> PhotoPlaceholderLabel(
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
    }
}

/** Placeholder inside an unloaded photo well: glyph, sans title, and its size as a mono label. */
@Composable
private fun PhotoPlaceholderLabel(title: String, subtitle: String?, tint: Color, monoSubtitle: Boolean) {
    val palette = LocalPaperPalette.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        PaperHeroIcon(icon = PaperIcons.EyeOff, tint = tint, size = 28.dp)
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

/** A photo that was loaded. It keeps its bytes: the cache may have let go of them by the time it is opened. */
internal class PlaceFeedPhoto(val attachment: NostrProtocol.MediaAttachment, private val bytes: ByteArray) {
    fun forViewer(caption: PhotoCaption): ViewerPhoto {
        val type = when (attachment.mimeType) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> "jpg"
        }
        return ViewerPhoto(
            name = "bitchat_${attachment.sha256Hex.take(12)}.$type",
            caption = caption,
            decode = { decodeSampled(bytes, maxDimension = 2560) },
            open = { bytes.inputStream() }
        )
    }
}

/** Every photo of [post] that was loaded, [opened] among them, for the full-screen viewer. */
internal fun loadedPhotosOf(post: PlaceFeedPost, opened: PlaceFeedPhoto): List<PlaceFeedPhoto> =
    post.attachments.mapNotNull { attachment ->
        if (attachment.id == opened.attachment.id) return@mapNotNull opened
        PlaceFeedMediaService.getCachedBytes(attachment.sha256Hex)?.let { PlaceFeedPhoto(attachment, it) }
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
