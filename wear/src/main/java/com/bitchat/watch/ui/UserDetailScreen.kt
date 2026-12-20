package com.bitchat.watch.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Verified
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.bitchat.watch.R
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.ui.theme.ChatVisualTokens
import com.bitchat.watch.ui.theme.LocalBitchatPalette
import com.bitchat.watch.ui.theme.colorForPeer

@Composable
fun UserDetailScreen(
    peerID: String,
    onOpenVerification: () -> Unit
) {
    val mesh = WearMeshService.peek()
    val revision by WearPeerIdentityState.revision.collectAsState()
    val identity = androidx.compose.runtime.remember(peerID, revision) {
        WearPeerIdentityState.snapshot(peerID, mesh)
    }
    val nickname = mesh?.getPeerNickname(peerID) ?: peerID.take(8)
    val listState = rememberScalingLazyListState()
    val palette = LocalBitchatPalette.current
    val favoriteLit = identity.isFavorite || identity.theyFavoritedUs

    ScreenScaffold(scrollState = listState) { scaffoldPadding ->
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = scaffoldPadding
        ) {
            item {
                // Profile head: gradient avatar, name, and the short peer ID as data (mono).
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                ) {
                    PeerAvatar(
                        name = nickname,
                        color = colorForPeer(nickname + peerID, palette),
                        size = 44.dp,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                    Text(
                        text = nickname,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = peerID.take(8),
                        style = ChatVisualTokens.TimestampStyle.copy(fontSize = 11.sp, lineHeight = 14.sp),
                        color = palette.textTertiary
                    )
                }
            }

            item {
                FilledTonalButton(
                    onClick = {
                        mesh?.let {
                            WearPeerIdentityState.setFavorite(
                                peerID = peerID,
                                isFavorite = !identity.isFavorite,
                                mesh = it
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    icon = {
                        IconTile(
                            painter = painterResource(
                                if (identity.isFavorite) {
                                    R.drawable.ic_spec_star_filled
                                } else {
                                    R.drawable.ic_spec_star
                                }
                            ),
                            tint = if (favoriteLit) {
                                palette.accentOrange
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    },
                    secondaryLabel = favoriteSubtitle(identity)?.let { subtitle ->
                        {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.accentOrange,
                                maxLines = 1
                            )
                        }
                    }
                ) {
                    Text(
                        text = if (identity.isFavorite) "Favorited" else "Favorite",
                        maxLines = 1
                    )
                }
            }

            item {
                FilledTonalButton(
                    onClick = onOpenVerification,
                    modifier = Modifier.fillMaxWidth(),
                    icon = {
                        IconTile(
                            icon = if (identity.isVerified) {
                                Icons.Filled.Verified
                            } else {
                                Icons.Filled.Shield
                            },
                            tint = if (identity.isVerified) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    },
                    secondaryLabel = if (identity.isVerified) null else {
                        {
                            Text(
                                text = "Compare codes",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                ) {
                    Text(
                        text = if (identity.isVerified) "Verified" else "Verify",
                        maxLines = 1
                    )
                }
            }
        }
    }
}

private fun favoriteSubtitle(identity: WearPeerIdentitySnapshot): String? = when {
    identity.isFavorite && identity.theyFavoritedUs -> "Mutual"
    identity.theyFavoritedUs -> "Favors you"
    else -> null
}
