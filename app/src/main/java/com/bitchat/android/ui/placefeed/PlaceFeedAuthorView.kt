package com.bitchat.android.ui.placefeed

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.ui.SheetDestructiveButton
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalBitchatPalette
import kotlinx.coroutines.delay

/**
 * Author profile: who this key is (as far as this device knows), its `npub`, and block/unblock.
 * Lists the author's posts in the current place so a profile is never a dead end.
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
            contentPadding = PaddingValues(
                start = PlaceFeedHorizontalPadding,
                end = PlaceFeedHorizontalPadding,
                bottom = 32.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "hero") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PlaceFeedAvatar(name = name, color = tint, size = 64.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = "@$name",
                            style = ChatVisualTokens.SenderStyle,
                            fontSize = 18.sp,
                            color = tint
                        )
                        Text(
                            text = "#$suffix",
                            fontFamily = BitchatFontFamily,
                            fontSize = 14.sp,
                            color = tint.copy(alpha = ChatVisualTokens.SenderSuffixAlpha)
                        )
                        PlaceFeedTrustMark(trust, size = 16.dp)
                    }
                    Text(
                        text = when {
                            isOwn -> stringResource(R.string.place_feed_author_you)
                            trust == PlaceFeedAuthorTrust.VERIFIED -> stringResource(R.string.place_feed_author_verified)
                            trust == PlaceFeedAuthorTrust.FAVORITE -> stringResource(R.string.place_feed_author_favorite)
                            else -> stringResource(R.string.place_feed_author_unknown)
                        },
                        fontFamily = BitchatFontFamily,
                        fontSize = 12.sp,
                        color = colorScheme.onSurfaceVariant
                    )
                }
            }

            if (npub != null) {
                item(key = "npub") {
                    Surface(shape = PlaceFeedCardShape, color = colorScheme.surface) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.place_feed_author_npub),
                                    fontFamily = BitchatFontFamily,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colorScheme.onSurface
                                )
                                Text(
                                    text = shortNpub(npub),
                                    fontFamily = BitchatFontFamily,
                                    fontSize = 12.sp,
                                    color = colorScheme.onSurfaceVariant,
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
                }
            }

            if (!isOwn) {
                item(key = "block") {
                    SheetDestructiveButton(
                        text = if (isBlocked) {
                            stringResource(R.string.place_feed_unblock_author)
                        } else {
                            stringResource(R.string.place_feed_block_author)
                        },
                        onClick = if (isBlocked) onUnblock else onBlock,
                        isDestructive = !isBlocked
                    )
                }
            }

            if (postsHere.isNotEmpty() && !isBlocked) {
                item(key = "posts_label") {
                    Text(
                        text = stringResource(R.string.place_feed_author_posts_here).uppercase(),
                        fontFamily = BitchatFontFamily,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.8.sp,
                        color = palette.textTertiary,
                        modifier = Modifier.padding(start = 4.dp, top = 14.dp)
                    )
                }
                items(postsHere, key = { it.id }) { post ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(PlaceFeedCardShape)
                            .background(colorScheme.surface)
                            .clickable { onOpenPost(post) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = relativeTimeLabel(post.createdAtSeconds, nowSeconds),
                            fontFamily = BitchatFontFamily,
                            fontSize = 11.sp,
                            color = palette.textTertiary
                        )
                        Text(
                            text = post.content,
                            style = ChatVisualTokens.MessageBodyStyle,
                            color = colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
