package com.bitchat.watch.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.bitchat.android.services.AppStateStore
import com.bitchat.watch.R
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.ui.theme.ChatVisualTokens
import com.bitchat.watch.ui.theme.LocalBitchatPalette
import com.bitchat.watch.ui.theme.colorForPeer

/**
 * Internal debug screen (M2): raw peer list with RSSI. Kept for troubleshooting; the real
 * people screen arrives in M4.
 */
@Composable
fun PeerDebugScreen() {
    val peers by AppStateStore.peers.collectAsState()
    val mesh = WearMeshService.peek()
    val listState = rememberScalingLazyListState()
    val palette = LocalBitchatPalette.current
    val nicknames = mesh?.getPeerNicknames() ?: emptyMap()
    val rssi = mesh?.getPeerRSSI() ?: emptyMap()
    val identityRevision by WearPeerIdentityState.revision.collectAsState()

    ScreenScaffold(scrollState = listState) { scaffoldPadding ->
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = scaffoldPadding
        ) {
            item {
                ListHeader {
                    Text(
                        text = "Peers (${peers.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            if (peers.isEmpty()) {
                item {
                    WearEmptyState(
                        text = "Scanning for bitchat devices…",
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
            }
            items(peers) { peerID ->
                val nick = nicknames[peerID] ?: peerID.take(8)
                val encrypted = mesh?.hasEstablishedSession(peerID) == true
                val identity = androidx.compose.runtime.remember(peerID, identityRevision) {
                    WearPeerIdentityState.snapshot(peerID, mesh)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.large)
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PeerAvatar(
                        name = nick,
                        color = colorForPeer(nick + peerID, palette),
                        size = 20.dp,
                        modifier = Modifier.padding(end = 6.dp)
                    )
                    Text(
                        text = nick,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (encrypted) {
                        NoiseLockIcon(
                            state = NoiseSessionUiState.Established,
                            size = 11.dp,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                    if (identity.isFavorite) {
                        Icon(
                            painter = painterResource(R.drawable.ic_spec_star_filled),
                            contentDescription = "Favorite",
                            tint = palette.accentOrange,
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .size(11.dp)
                        )
                    }
                    if (identity.isVerified) {
                        Icon(
                            imageVector = Icons.Filled.Verified,
                            contentDescription = "Verified",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .size(11.dp)
                        )
                    }
                    rssi[peerID]?.let {
                        Text(
                            text = "${it}dBm",
                            style = ChatVisualTokens.TimestampStyle,
                            color = palette.textTertiary,
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
            }
        }
    }
}
