package com.bitchat.android.ui.placefeed

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatTonalButton
import com.bitchat.android.core.ui.component.polished.GroupedDivider
import com.bitchat.android.core.ui.component.polished.GroupedHorizontalMargin
import com.bitchat.android.core.ui.component.polished.SectionTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.ui.theme.BitchatMonoFontFamily
import com.bitchat.android.ui.theme.LocalBitchatPalette
import kotlinx.coroutines.delay

/**
 * Author profile: who this key is (as far as this device knows), its `npub`, and block/unblock.
 * Lists the author's posts in the current place so a profile is never a dead end.
 *
 * A centred hero (large gradient avatar, name, mono `#suffix`, trust line) over grouped cards.
 */
@Composable
internal fun PlaceFeedAuthorView(
    pubkey: String,
    nickname: String?,
    trust: PlaceFeedAuthorTrust,
    isOwn: Boolean,
    isBlocked: Boolean,
    postsHere: List<PlaceFeedPost>,
    nowSeconds: Long,
    onCopyNpub: (String) -> Unit,
    onBlock: () -> Unit,
    onUnblock: () -> Unit,
    onOpenPost: (PlaceFeedPost) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val npub = remember(pubkey) { npubFor(pubkey) }
    val name = nickname?.trim()?.takeIf { it.isNotEmpty() } ?: "anon"
    val suffix = pubkey.takeLast(4).lowercase()
    val tint = if (isOwn) palette.accentOrange else authorColor(pubkey)
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_600L)
            copied = false
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        BitchatSheetTopBar(
            onClose = onClose,
            navigationIcon = { BackIcon(onBack) },
            title = { SubViewTitle(stringResource(R.string.place_feed_author_title)) }
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp)
        ) {
            item(key = "hero") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = GroupedHorizontalMargin, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PlaceFeedAvatar(name = name, color = tint, size = 80.dp)
                    Row(
                        modifier = Modifier.padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.headlineSmall,
                            color = colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Text(
                            text = "#$suffix",
                            style = MaterialTheme.typography.titleMedium.copy(fontFamily = BitchatMonoFontFamily),
                            color = palette.textTertiary,
                            maxLines = 1
                        )
                        PlaceFeedTrustMark(trust, size = 18.dp)
                    }
                    val (statusText, statusColor) = when {
                        isOwn -> stringResource(R.string.place_feed_author_you) to palette.accentOrange
                        trust == PlaceFeedAuthorTrust.VERIFIED ->
                            stringResource(R.string.place_feed_author_verified) to colorScheme.primary
                        trust == PlaceFeedAuthorTrust.FAVORITE ->
                            stringResource(R.string.place_feed_author_favorite) to palette.accentOrange
                        else -> stringResource(R.string.place_feed_author_unknown) to colorScheme.onSurfaceVariant
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = statusColor,
                        textAlign = TextAlign.Center
                    )
                }
            }

            if (npub != null) {
                item(key = "npub") {
                    PlaceFeedSection(label = null, topGap = 16.dp) {
                        PlaceFeedRow(
                            title = stringResource(R.string.place_feed_author_npub),
                            subtitle = AnnotatedString(shortNpub(npub)),
                            subtitleMono = true,
                            trailing = {
                                TextAction(
                                    text = if (copied) {
                                        stringResource(R.string.place_feed_copied)
                                    } else {
                                        stringResource(R.string.place_feed_copy)
                                    },
                                    onClick = {
                                        onCopyNpub(npub)
                                        copied = true
                                    }
                                )
                            }
                        )
                    }
                }
            }

            if (!isOwn) {
                item(key = "block") {
                    BitchatTonalButton(
                        text = if (isBlocked) {
                            stringResource(R.string.place_feed_unblock_author)
                        } else {
                            stringResource(R.string.place_feed_block_author)
                        },
                        onClick = if (isBlocked) onUnblock else onBlock,
                        icon = if (isBlocked) Icons.Outlined.LockOpen else Icons.Outlined.Block,
                        contentColor = if (isBlocked) colorScheme.primary else colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = GroupedHorizontalMargin, end = GroupedHorizontalMargin, top = 16.dp)
                    )
                }
            }

            if (postsHere.isNotEmpty() && !isBlocked) {
                item(key = "posts_label") {
                    SectionTitle(
                        text = stringResource(R.string.place_feed_author_posts_here),
                        modifier = Modifier.padding(
                            start = GroupedHorizontalMargin + 4.dp,
                            end = GroupedHorizontalMargin + 4.dp,
                            top = 24.dp,
                            bottom = 8.dp
                        )
                    )
                }
                // One lazy item per post, stitched into a single grouped card by their corners.
                itemsIndexed(postsHere, key = { _, post -> post.id }) { index, post ->
                    val first = index == 0
                    val last = index == postsHere.lastIndex
                    val shape = RoundedCornerShape(
                        topStart = if (first) 16.dp else 0.dp,
                        topEnd = if (first) 16.dp else 0.dp,
                        bottomStart = if (last) 16.dp else 0.dp,
                        bottomEnd = if (last) 16.dp else 0.dp
                    )
                    Column(
                        modifier = Modifier
                            .padding(horizontal = GroupedHorizontalMargin)
                            .clip(shape)
                            .background(palette.card)
                    ) {
                        if (!first) GroupedDivider()
                        AuthorPostRow(
                            post = post,
                            nowSeconds = nowSeconds,
                            onClick = { onOpenPost(post) }
                        )
                    }
                }
            }
        }
    }
}

/** One of the author's posts: relative time over up to three lines of text, opens its thread. */
@Composable
private fun AuthorPostRow(post: PlaceFeedPost, nowSeconds: Long, onClick: () -> Unit) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.place_feed_open_thread), onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = relativeTimeLabel(post.createdAtSeconds, nowSeconds),
                style = MaterialTheme.typography.bodySmall,
                color = LocalBitchatPalette.current.textTertiary
            )
            Text(
                text = post.content,
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = LocalBitchatPalette.current.textTertiary,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}
