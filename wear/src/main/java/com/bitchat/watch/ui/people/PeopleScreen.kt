package com.bitchat.watch.ui.people

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.LocalReduceMotion
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.crew.CrewRadarStore
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.avatarWash
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.watch.groups.WearGroupRuntime
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.ui.WearReveal
import com.bitchat.watch.ui.WearSwap
import com.bitchat.watch.ui.chat.WearChatState
import com.bitchat.watch.ui.chat.unreadDescription
import com.bitchat.watch.ui.easedCountWidth
import com.bitchat.watch.ui.theme.ChatVisualTokens
import com.bitchat.watch.ui.wearTween
import com.bitchat.watch.ui.withVerticalClearance

@Composable
fun PeopleScreen(onOpenDm: (String) -> Unit, onEditNickname: () -> Unit) {
    val peers by AppStateStore.peers.collectAsState()
    val unread by WearChatState.unreadDms.collectAsState()
    val mesh = WearMeshService.peek()
    val context = LocalContext.current
    val runtime = remember(context) { WearGroupRuntime.getInstance(context) }
    val groups by runtime.groups.collectAsState()
    val unseenGroups by runtime.unseenGroupIDs.collectAsState()
    val crewPins by runtime.crewPins.collectAsState()
    val sortedGroups = remember(groups, unread, unseenGroups) {
        groups.sortedWith(
            compareByDescending<BitchatGroup> { (unread[it.peerID] ?: 0) > 0 || it.peerID in unseenGroups }
                .thenBy { it.name.lowercase() }
        )
    }
    val listState = rememberTransformingLazyColumnState(initialAnchorItemIndex = 1)
    val transformationSpec = rememberTransformationSpec()
    val reduceMotion = LocalReduceMotion.current
    val fadeSpec = if (reduceMotion) null else tween<Float>(BitchatMotion.STANDARD_MS)
    val placementSpec = if (reduceMotion) null else tween<IntOffset>(BitchatMotion.STANDARD_MS)
    val palette = LocalPaperPalette.current
    val nicknames = mesh?.getPeerNicknames() ?: emptyMap()
    val identityRevision by WearPeerIdentityState.revision.collectAsState()

    // Peers with unread messages float to the top so they are easy to see and reach.
    val sortedPeers = androidx.compose.runtime.remember(
        peers,
        unread,
        nicknames,
        identityRevision
    ) {
        peers.sortedWith(
            compareByDescending<String> { (unread[it] ?: 0) > 0 }
                .thenBy { (nicknames[it] ?: it).lowercase() }
        )
    }

    // The list opens with your own row in the middle of the display, where it is widest, and any
    // row down to the last can be brought there.
    val halfHeight = LocalConfiguration.current.screenHeightDp.dp / 2

    ScreenScaffold(scrollState = listState) { scaffoldPadding ->
        TransformingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(RowGap),
            contentPadding = scaffoldPadding.withVerticalClearance(
                layoutDirection = LocalLayoutDirection.current,
                top = maxOf(
                    scaffoldPadding.calculateTopPadding(),
                    halfHeight - RowHeight / 2 - RowGap - HeaderHeight
                ),
                bottom = maxOf(
                    scaffoldPadding.calculateBottomPadding(),
                    halfHeight - RowHeight / 2
                )
            )
        ) {
            item(key = "header") {
                ListHeader(
                    modifier = Modifier
                        .animateItem(fadeSpec, placementSpec, fadeSpec)
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "People",
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                        WearReveal(
                            peers.size.takeIf { it > 0 },
                            style = PaperRevealStyle.Inline
                        ) { count ->
                            Text(
                                text = "$count",
                                style = ChatVisualTokens.MonoValueStyle,
                                color = palette.inkFaint,
                                modifier = Modifier.padding(start = 6.dp).easedCountWidth()
                            )
                        }
                    }
                }
            }
            item(key = "self") {
                SelfRow(
                    nickname = mesh?.nickname ?: "me",
                    onClick = onEditNickname,
                    modifier = Modifier
                        .animateItem(fadeSpec, placementSpec, fadeSpec)
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                )
            }
            items(sortedGroups, key = { it.peerID }) { group ->
                GroupRow(
                    name = group.name,
                    memberCount = group.members.size,
                    unreadCount = unread[group.peerID] ?: 0,
                    isUnseen = group.peerID in unseenGroups,
                    needsHelp = CrewRadarStore.urgent(
                        crewPins[group.peerID].orEmpty().values, mesh?.getIdentityFingerprint().orEmpty()
                    ).isNotEmpty(),
                    onClick = { onOpenDm(group.peerID) },
                    modifier = Modifier
                        .animateItem(fadeSpec, placementSpec, fadeSpec)
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                )
            }
            if (peers.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = "No one on the mesh yet\nScanning…",
                        style = ChatVisualTokens.SystemActionStyle,
                        color = palette.inkFaint,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .animateItem(fadeSpec, placementSpec, fadeSpec)
                            .fillMaxWidth()
                            .padding(vertical = 12.dp)
                    )
                }
            }
            items(sortedPeers, key = { it }) { peerID ->
                val nick = nicknames[peerID] ?: peerID.take(8)
                val identity = WearPeerIdentityState.snapshot(peerID, mesh)
                PersonRow(
                    nickname = nick,
                    peerID = peerID,
                    encrypted = mesh?.hasEstablishedSession(peerID) == true,
                    isFavorite = identity.isFavorite,
                    isVerified = identity.isVerified,
                    unreadCount = unread[peerID] ?: 0,
                    onClick = { onOpenDm(peerID) },
                    modifier = Modifier
                        .animateItem(fadeSpec, placementSpec, fadeSpec)
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                )
            }
        }
    }
}

private val HeaderHeight = 48.dp
private val RowHeight = 52.dp
private val RowGap = 4.dp

/** The avatar stands as far from the row's end as from its top and bottom. */
private val RowPadding = PaddingValues(start = 10.dp, top = 6.dp, end = 14.dp, bottom = 6.dp)

@Composable
private fun SelfRow(
    nickname: String,
    onClick: () -> Unit,
    transformation: SurfaceTransformation,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        contentPadding = RowPadding,
        transformation = transformation
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WearPersonAvatar(name = nickname, color = palette.accentOrange)
            Text(
                text = nickname,
                style = ChatVisualTokens.RowTitleStyle,
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 9.dp).weight(1f)
            )
            Icon(
                imageVector = PaperIcons.Pencil,
                contentDescription = "You, rename",
                tint = palette.inkMuted,
                modifier = Modifier.padding(start = 6.dp).size(16.dp)
            )
        }
    }
}

/**
 * One line per person: avatar in their stable color with its trust marks, name, and unread
 * messages as an orange count pill at the end. Every row has the same height, so the list
 * reads as a list instead of a stack of differently sized cards.
 */
@Composable
private fun PersonRow(
    nickname: String,
    peerID: String,
    encrypted: Boolean,
    isFavorite: Boolean,
    isVerified: Boolean,
    unreadCount: Int,
    onClick: () -> Unit,
    transformation: SurfaceTransformation,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        contentPadding = RowPadding,
        transformation = transformation
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WearPersonAvatar(
                name = nickname,
                color = colorForPeer(PeerIdentity.mesh(peerID), palette),
                isFavorite = isFavorite,
                isVerified = isVerified
            )
            // Name and lock take the free width, which pins the pill to the row's end.
            Row(
                modifier = Modifier.padding(start = 9.dp).weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = nickname,
                    style = ChatVisualTokens.RowTitleStyle,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                WearReveal(encrypted, style = PaperRevealStyle.Inline) {
                    NoiseLockIcon(
                        state = NoiseSessionUiState.Established,
                        size = 12.dp,
                        modifier = Modifier.padding(start = 5.dp)
                    )
                }
            }
            WearReveal(
                unreadCount.takeIf { it > 0 },
                style = PaperRevealStyle.Inline
            ) { count ->
                UnreadPill(count = count, modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}

/** A private group: how many are in it, and a red mark while one of them asks for help. */
@Composable
internal fun GroupRow(
    name: String,
    memberCount: Int,
    unreadCount: Int,
    isUnseen: Boolean,
    needsHelp: Boolean,
    onClick: () -> Unit,
    transformation: SurfaceTransformation,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val markTint by animateColorAsState(
        if (needsHelp) palette.accentRed else palette.ink,
        wearTween(BitchatMotion.STANDARD_MS),
        label = "groupMark"
    )
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        contentPadding = RowPadding,
        transformation = transformation
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(32.dp).background(avatarWash(markTint, palette), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                WearSwap(needsHelp) { isUrgent ->
                    Icon(
                        imageVector = if (isUrgent) PaperIcons.Siren else PaperIcons.Users,
                        contentDescription = if (isUrgent) "Needs help" else "Group",
                        tint = markTint,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
            Text(
                text = name,
                style = ChatVisualTokens.RowTitleStyle,
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 9.dp).weight(1f)
            )
            when {
                unreadCount > 0 -> UnreadPill(count = unreadCount, modifier = Modifier.padding(start = 6.dp))
                isUnseen -> Box(
                    Modifier.padding(start = 6.dp).size(9.dp).background(palette.accentOrange, CircleShape)
                        .semantics { contentDescription = "New group" }
                )
                else -> Text(
                    text = "$memberCount",
                    style = ChatVisualTokens.MonoValueStyle,
                    color = palette.inkFaint,
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }
    }
}

@Composable
internal fun UnreadPill(count: Int, modifier: Modifier = Modifier) {
    val description = unreadDescription(count)
    Text(
        text = if (count > 99) "99+" else "$count",
        style = ChatVisualTokens.MonoValueStyle.copy(
            fontWeight = FontWeight.SemiBold,
            fontSize = 11.sp,
            lineHeight = 13.sp
        ),
        color = MaterialTheme.colorScheme.onTertiary,
        maxLines = 1,
        modifier = modifier
            .semantics { contentDescription = description }
            .clip(CircleShape)
            .background(LocalPaperPalette.current.accentOrange)
            .easedCountWidth()
            .padding(horizontal = 7.dp, vertical = 2.dp)
    )
}
