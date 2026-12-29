package com.bitchat.android.ui.placefeed

import androidx.compose.ui.zIndex
import com.bitchat.android.core.ui.component.sheet.rememberTopBarAlpha
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.MaterialTheme
import com.bitchat.android.util.RtlBidiHelper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import kotlinx.coroutines.delay

/**
 * Author profile: who this key is (as far as this device knows), its `npub`, and block/unblock.
 * Lists the author's posts in the current place so a profile is never a dead end.
 *
 * Laid out like a Soft Paper profile: a centred identity disc and sans name, then grouped cards
 * for the key and the one moderation action, then the author's posts as compact cards.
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
    val palette = LocalPaperPalette.current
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

    val listState = rememberLazyListState()
    Column(modifier = Modifier.fillMaxSize()) {
        BitchatSheetTopBar(
            backgroundAlpha = rememberTopBarAlpha(listState),
            modifier = Modifier.zIndex(1f),
            onClose = onClose,
            navigationIcon = { BackIcon(onBack) },
            title = { SubViewTitle(stringResource(R.string.place_feed_author_title)) }
        )
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = PlaceFeedHorizontalPadding,
                end = PlaceFeedHorizontalPadding,
                bottom = 32.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "hero") {
                Column(
                    modifier = Modifier
                        .animateItem()
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PlaceFeedAvatar(name = name, color = tint, size = 72.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = name,
                            style = PaperType.title,
                            color = palette.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = RtlBidiHelper.isolateLtr("#$suffix"),
                                style = PaperType.monoValue,
                                color = palette.inkFaint
                            )
                            PlaceFeedTrustMark(trust, size = 16.dp)
                        }
                    }
                    MonoLabel(
                        text = when {
                            isOwn -> stringResource(R.string.place_feed_author_you)
                            trust == PlaceFeedAuthorTrust.VERIFIED -> stringResource(R.string.place_feed_author_verified)
                            trust == PlaceFeedAuthorTrust.FAVORITE -> stringResource(R.string.place_feed_author_favorite)
                            else -> stringResource(R.string.place_feed_author_unknown)
                        },
                        color = when {
                            isOwn -> palette.accentOrange
                            trust == PlaceFeedAuthorTrust.VERIFIED -> palette.accentGreen
                            else -> palette.inkFaint
                        }
                    )
                }
            }

            if (npub != null || !isOwn) {
                item(key = "npub") {
                    PaperCard(modifier = Modifier.animateItem().fillMaxWidth()) {
                        if (npub != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .padding(start = PaperSpacing.Card, end = 12.dp, top = 12.dp, bottom = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                PaperRowIcon(iconRes = R.drawable.ic_spec_person)
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    MonoLabel(text = stringResource(R.string.place_feed_author_npub))
                                    Text(
                                        text = shortNpub(npub),
                                        style = PaperType.monoValue,
                                        color = palette.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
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
                        }
                        if (!isOwn) {
                            if (npub != null) PaperDivider(startInset = PlaceFeedRowDividerInset)
                            // Blocking is the one red thing on the profile; unblocking is plain ink.
                            PaperRow(
                                title = if (isBlocked) {
                                    stringResource(R.string.place_feed_unblock_author)
                                } else {
                                    stringResource(R.string.place_feed_block_author)
                                },
                                titleColor = if (isBlocked) palette.ink else palette.accentRed,
                                leading = {
                                    PaperRowIcon(
                                        icon = PaperIcons.Ban,
                                        tint = if (isBlocked) palette.ink else palette.accentRed
                                    )
                                },
                                onClick = if (isBlocked) onUnblock else onBlock
                            )
                        }
                    }
                }
            }

            if (postsHere.isNotEmpty() && !isBlocked) {
                item(key = "posts_label") {
                    PaperSectionHeader(
                        text = stringResource(R.string.place_feed_author_posts_here),
                        modifier = Modifier.animateItem().padding(top = PaperSpacing.Group - 12.dp)
                    )
                }
                items(postsHere, key = { it.id }) { post ->
                    PaperCard(
                        modifier = Modifier.animateItem().fillMaxWidth(),
                        shape = PaperShapes.CardSmall,
                        onClick = { onOpenPost(post) },
                        contentPadding = PaddingValues(horizontal = PaperSpacing.Card, vertical = 14.dp)
                    ) {
                        Text(
                            text = relativeTimeLabel(post.createdAtSeconds, nowSeconds),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkFaint
                        )
                        Text(
                            text = post.content,
                            style = ChatVisualTokens.MessageBodyStyle,
                            color = palette.ink,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }
        }
    }
}
