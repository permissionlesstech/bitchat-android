package com.bitchat.android.ui.groups

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.ConfirmationDialog
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.features.walkie.WalkieTarget
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupCommandResult
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.groups.MemberRoute
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.crew.CrewRadarRow
import com.bitchat.android.ui.crew.CrewRadarSheet
import com.bitchat.android.ui.people.GroupAvatar
import com.bitchat.android.ui.people.MuteAction
import com.bitchat.android.ui.people.OverviewAction
import com.bitchat.android.ui.people.OverviewActions
import com.bitchat.android.ui.people.OverviewAvatarSize
import com.bitchat.android.ui.people.OverviewHero
import com.bitchat.android.ui.people.OverviewPage
import com.bitchat.android.ui.people.PeerAvatarSize
import com.bitchat.android.ui.people.SharedMediaStrip
import com.bitchat.android.ui.people.groupAvatarMembers
import com.bitchat.android.ui.people.rememberIsLiveVoiceEnabled
import com.bitchat.android.ui.people.rememberIsMuted
import com.bitchat.android.ui.people.rememberSharedMedia
import com.bitchat.android.ui.settings.RowChevron
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer

/** A group: what can be done with it, what was shared in it, and its members, whom admins manage. */
@Composable
internal fun GroupInfoPage(
    group: BitchatGroup,
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    onDismiss: () -> Unit,
    onOpenWalkieTalkie: (WalkieTarget) -> Unit,
    onOpenMember: (GroupMember) -> Unit,
    onShowSharedMedia: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val isMuted = rememberIsMuted(group.peerID, viewModel)
    val isLiveVoiceEnabled = rememberIsLiveVoiceEnabled()
    val media = rememberSharedMedia(group.peerID, viewModel).orEmpty()
    var showsRadar by rememberSaveable { mutableStateOf(false) }
    val myFingerprint = remember { viewModel.getMyFingerprint().lowercase() }
    val canManage = group.isAdmin(myFingerprint)
    val routes = memberRoutes(group, viewModel)
    var problem by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var isAdding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<GroupMember?>(null) }
    var isLeaving by remember { mutableStateOf(false) }

    fun change(
        onSuccess: () -> Unit = {},
        change: suspend GroupRuntime.() -> GroupCommandResult
    ) {
        isBusy = true
        viewModel.changeGroup(change) { result ->
            isBusy = false
            problem = result.message.takeUnless { result.success }
            if (result.success) onSuccess()
        }
    }

    OverviewPage(title = R.string.group_info, onDismiss = onDismiss) {
        item {
            OverviewHero(
                name = group.name,
                caption = stringResource(
                    R.string.group_members_summary,
                    group.members.size,
                    BitchatGroup.MAX_MEMBERS
                )
            ) {
                GroupAvatar(
                    name = group.name,
                    color = colorForPeer(PeerIdentity.mesh(group.peerID), palette),
                    members = remember(group.members, myFingerprint, palette) {
                        groupAvatarMembers(group.members, myFingerprint, palette)
                    },
                    size = OverviewAvatarSize,
                    modifier = Modifier.clearAndSetSemantics { }
                )
            }
            problem?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.accentRed,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                )
            }
        }
        item {
            OverviewActions {
                // Live voice reaches only members with a session on the mesh.
                if (isLiveVoiceEnabled && routes.any { (member, route) ->
                        route == MemberRoute.MESH && member != myFingerprint
                    }
                ) {
                    OverviewAction(
                        label = stringResource(R.string.walkie_title),
                        icon = PaperIcons.Radio,
                        onClick = { onOpenWalkieTalkie(WalkieTarget.Group(group.peerID, group.name)) }
                    )
                }
                MuteAction(isMuted, onToggle = { viewModel.toggleConversationMuted(group.peerID) })
            }
        }
        item {
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                CrewRadarRow(group, myFingerprint, onOpen = { showsRadar = true })
            }
        }
        if (media.isNotEmpty()) {
            item { SharedMediaStrip(media, onShowAll = onShowSharedMedia) }
        }
        item {
            PaperSectionHeader(stringResource(R.string.group_members))
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                GroupMemberRows(
                    group = group,
                    myFingerprint = myFingerprint,
                    routes = routes,
                    canManage = canManage,
                    isBusy = isBusy,
                    onSetAdmin = { member, isAdmin ->
                        change { setAdmin(group.peerID, member.fingerprint, isAdmin) }
                    },
                    onRemove = { removing = it },
                    onOpen = onOpenMember,
                    onAdd = { isAdding = true }
                )
            }
        }
        item {
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                LeaveGroupRow(isEnabled = !isBusy, onClick = { isLeaving = true })
            }
        }
    }

    if (showsRadar) {
        CrewRadarSheet(
            group = group,
            myFingerprint = myFingerprint,
            accessPrompts = accessPrompts,
            onDismiss = { showsRadar = false }
        )
    }
    if (isAdding) {
        AddMembersSheet(
            group = group,
            viewModel = viewModel,
            accessPrompts = accessPrompts,
            onAdd = { fingerprints ->
                isAdding = false
                change { invite(group.peerID, fingerprints) }
            },
            onDismiss = { isAdding = false }
        )
    }
    removing?.let { member ->
        ConfirmationDialog(
            title = stringResource(R.string.group_remove_title, member.nickname),
            text = stringResource(R.string.group_remove_explanation),
            confirm = R.string.group_remove,
            onConfirm = { change { remove(group.peerID, member.fingerprint) } },
            onDismiss = { removing = null }
        )
    }
    if (isLeaving) {
        ConfirmationDialog(
            title = stringResource(R.string.group_leave_title),
            text = stringResource(R.string.group_leave_explanation),
            confirm = R.string.group_leave,
            onConfirm = { change(onSuccess = onDismiss) { leave(group.peerID) } },
            onDismiss = { isLeaving = false }
        )
    }
}

/** The roster, with a way to add someone below it for admins of a group that is not full. */
@Composable
private fun GroupMemberRows(
    group: BitchatGroup,
    myFingerprint: String,
    routes: Map<String, MemberRoute>,
    canManage: Boolean,
    /** Another change is on its way, so the members cannot be managed right now. */
    isBusy: Boolean,
    onSetAdmin: (GroupMember, Boolean) -> Unit,
    onRemove: (GroupMember) -> Unit,
    onOpen: (GroupMember) -> Unit,
    onAdd: () -> Unit
) {
    group.members.forEachIndexed { index, member ->
        if (index > 0) PaperDivider(startInset = GroupPersonDividerInset)
        MemberRow(
            member = member,
            isSelf = member.fingerprint == myFingerprint,
            role = when {
                member.fingerprint == group.creatorFingerprint -> R.string.group_creator
                group.isAdmin(member.fingerprint) -> R.string.group_co_admin
                else -> null
            },
            route = routes[member.fingerprint],
            canManage = canManage && !isBusy &&
                member.fingerprint != group.creatorFingerprint &&
                member.fingerprint != myFingerprint,
            isAdmin = group.isAdmin(member.fingerprint),
            onSetAdmin = { isAdmin -> onSetAdmin(member, isAdmin) },
            onRemove = { onRemove(member) },
            onOpen = { onOpen(member) }
        )
    }
    if (canManage && group.members.size < BitchatGroup.MAX_MEMBERS) {
        PaperDivider(startInset = GroupPersonDividerInset)
        AddMembersRow(onClick = onAdd)
    }
}

@Composable
private fun LeaveGroupRow(isEnabled: Boolean, onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    PaperRow(
        title = stringResource(R.string.group_leave),
        titleColor = palette.accentRed,
        enabled = isEnabled,
        leading = {
            // As wide as the avatars above, so the text lines up with their names.
            Box(
                modifier = Modifier.width(PeerAvatarSize - 2.dp),
                contentAlignment = Alignment.Center
            ) {
                PaperRowIcon(
                    icon = PaperIcons.LogOut,
                    tint = palette.accentRed
                )
            }
        },
        onClick = onClick
    )
}

@Composable
private fun MemberRow(
    member: GroupMember,
    isSelf: Boolean,
    @StringRes role: Int?,
    route: MemberRoute?,
    canManage: Boolean,
    isAdmin: Boolean,
    onSetAdmin: (Boolean) -> Unit,
    onRemove: () -> Unit,
    /** Opens their profile. There is none of ourselves here. */
    onOpen: () -> Unit
) {
    val palette = LocalPaperPalette.current
    var isMenuOpen by remember { mutableStateOf(false) }
    val routeLabel = when (route) {
        MemberRoute.MESH -> R.string.group_route_mesh
        MemberRoute.NOSTR -> R.string.group_route_nostr
        MemberRoute.NONE, null -> null
    }
    val routeColor = when (route) {
        MemberRoute.MESH -> palette.accentGreen
        MemberRoute.NOSTR -> palette.accentPurple
        MemberRoute.NONE, null -> null
    }
    val details = listOfNotNull(role, routeLabel).map { stringResource(it) }
    GroupPersonRow(
        fingerprint = member.fingerprint,
        name = if (isSelf) stringResource(R.string.group_you, member.nickname) else member.nickname,
        avatarName = member.nickname,
        details = details.joinToString(" · "),
        detailDot = routeColor,
        isSelf = isSelf,
        modifier = if (isSelf) Modifier else Modifier.clickable(role = Role.Button, onClick = onOpen)
    ) {
        if (!canManage) {
            // As far from the edge as in the rows of the other cards.
            if (!isSelf) Box(Modifier.padding(end = 8.dp)) { RowChevron() }
            return@GroupPersonRow
        }
        Box {
            PaperIconButton(
                icon = PaperIcons.EllipsisVertical,
                contentDescription = stringResource(
                    R.string.cd_group_member_actions, member.nickname
                ),
                onClick = { isMenuOpen = true },
                elevated = false,
                container = Color.Transparent,
                tint = palette.inkMuted
            )
            PaperDropdownMenu(
                expanded = isMenuOpen,
                onDismissRequest = { isMenuOpen = false },
                actions = listOf(
                    PaperMenuAction(
                        title = stringResource(if (isAdmin) R.string.group_demote else R.string.group_make_admin),
                        icon = PaperIcons.ShieldCheck,
                        onClick = { onSetAdmin(!isAdmin) }
                    ),
                    PaperMenuAction(
                        title = stringResource(R.string.group_remove),
                        icon = PaperIcons.LogOut,
                        isDestructive = true,
                        onClick = onRemove
                    )
                )
            )
        }
    }
}

/** The way to add someone, lined up with the people above it. */
@Composable
private fun AddMembersRow(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 60.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(modifier = Modifier.width(PeerAvatarSize), contentAlignment = Alignment.Center) {
            PaperRowIcon(icon = PaperIcons.UserPlus)
        }
        Text(
            text = stringResource(R.string.group_add_members),
            style = MaterialTheme.typography.bodyLarge,
            color = LocalPaperPalette.current.ink
        )
    }
}

@Composable
private fun memberRoutes(group: BitchatGroup?, viewModel: ChatViewModel): Map<String, MemberRoute> {
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val sessions by viewModel.peerSessionStates.collectAsStateWithLifecycle()
    val routes by produceState(
        initialValue = emptyMap<String, MemberRoute>(), group, connectedPeers, sessions
    ) {
        value = group?.let { viewModel.groupMemberRoutes(it.peerID) }.orEmpty()
    }
    return routes
}
