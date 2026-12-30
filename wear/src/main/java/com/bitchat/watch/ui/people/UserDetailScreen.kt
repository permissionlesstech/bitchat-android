package com.bitchat.watch.ui.people

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Verified
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.watch.R
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.ui.WearReveal
import com.bitchat.watch.ui.WearSwap
import com.bitchat.watch.ui.theme.ChatVisualTokens
import com.bitchat.watch.ui.wearTween

@Composable
fun UserDetailScreen(
    peerID: String,
    onOpenVerification: () -> Unit,
    onOpenWalkie: () -> Unit = {}
) {
    val mesh = WearMeshService.peek()
    val revision by WearPeerIdentityState.revision.collectAsState()
    val identity = androidx.compose.runtime.remember(peerID, revision) {
        WearPeerIdentityState.snapshot(peerID, mesh)
    }
    val nickname = mesh?.getPeerNickname(peerID) ?: peerID.take(8)
    val listState = rememberScalingLazyListState()
    val palette = LocalPaperPalette.current
    val favoriteLit = identity.isFavorite || identity.theyFavoritedUs
    val favoriteTint by animateColorAsState(
        targetValue = if (favoriteLit) palette.accentOrange else palette.ink,
        animationSpec = wearTween(BitchatMotion.STANDARD_MS),
        label = "favoriteTint"
    )

    ScreenScaffold(scrollState = listState) { scaffoldPadding ->
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = scaffoldPadding
        ) {
            item {
                ListHeader {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            WearPersonAvatar(
                                name = nickname,
                                color = colorForPeer(PeerIdentity.mesh(peerID), palette),
                                size = 26.dp
                            )
                            Text(
                                text = nickname,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 7.dp).weight(1f, fill = false)
                            )
                        }
                        Text(
                            text = peerID.take(8),
                            style = ChatVisualTokens.TimestampStyle,
                            color = palette.inkFaint,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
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
                        WearSwap(identity.isFavorite) { isFavorite ->
                            Icon(
                                painter = painterResource(
                                    if (isFavorite) {
                                        R.drawable.ic_spec_star_filled
                                    } else {
                                        R.drawable.ic_spec_star
                                    }
                                ),
                                contentDescription = null,
                                tint = favoriteTint,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    },
                    // Always there, as a line that comes or goes moves the label above it.
                    secondaryLabel = {
                        WearReveal(favoriteSubtitle(identity)) { subtitle ->
                            WearSwap(subtitle, alignment = Alignment.TopStart) {
                                Text(
                                    text = it,
                                    style = ChatVisualTokens.SystemActionStyle,
                                    color = palette.inkFaint,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                ) {
                    WearSwap(identity.isFavorite, alignment = Alignment.TopStart) { isFavorite ->
                        Text(
                            text = if (isFavorite) "Favorited" else "Favorite",
                            maxLines = 1
                        )
                    }
                }
            }

            // Live push-to-talk with this person, on a screen of its own.
            item {
                FilledTonalButton(
                    onClick = onOpenWalkie,
                    modifier = Modifier.fillMaxWidth(),
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_spec_walkie_talkie),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                ) {
                    Text(text = "Walkie-talkie", maxLines = 1)
                }
            }

            item {
                FilledTonalButton(
                    onClick = onOpenVerification,
                    modifier = Modifier.fillMaxWidth(),
                    icon = {
                        Icon(
                            imageVector = if (identity.isVerified) {
                                Icons.Filled.Verified
                            } else {
                                PaperIcons.ShieldCheck
                            },
                            contentDescription = null,
                            tint = if (identity.isVerified) {
                                palette.accentGreen
                            } else {
                                palette.ink
                            },
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    secondaryLabel = if (identity.isVerified) null else {
                        {
                            Text(
                                text = "Compare codes",
                                style = ChatVisualTokens.SystemActionStyle,
                                color = palette.inkFaint,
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
