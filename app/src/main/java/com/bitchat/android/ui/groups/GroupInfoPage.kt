package com.bitchat.android.ui.groups

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealRows
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.easedTextHeight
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
import com.bitchat.android.ui.invite.GroupInviteSheet
import com.bitchat.android.ui.people.GroupAvatar
import com.bitchat.android.ui.people.MuteRow
import com.bitchat.android.ui.people.OverviewAvatarSize
import com.bitchat.android.ui.people.OverviewHero
import com.bitchat.android.ui.people.OverviewPage
import com.bitchat.android.ui.people.PeerAvatarSize
import com.bitchat.android.ui.people.SharedMediaStrip
import com.bitchat.android.ui.people.groupAvatarMembers
import com.bitchat.android.ui.people.overviewSection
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
    /** The group is no longer ours, and this page on its way out. */
    isGone: Boolean,
    /** True from asking to leave the group, whose page has to outlast it. False if that failed. */
    onLeaving: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    onOpenWalkieTalkie: (WalkieTarget) -> Unit,
    onOpenMember: (GroupMember) -> Unit,
    onShowSharedMedia: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val isMuted = rememberIsMuted(group.peerID, viewModel)
    val media = rememberSharedMedia(group.peerID, viewModel).orEmpty()
    var showsRadar by rememberSaveable { mutableStateOf(false) }
    val myFingerprint = remember { viewModel.getMyFingerprint().lowercase() }
    val canManage = group.isAdmin(myFingerprint)
    val canInvite = canManage && group.members.size < BitchatGroup.MAX_MEMBERS
    val loadedRoutes = memberRoutes(group, viewModel)
    val routes = loadedRoutes.orEmpty()
    // They arrive while the page still slides in, and what they add is then simply there.
    val hasRoutes = loadedRoutes != null
    var problem by remember { mutableStateOf<String?>(null) }
    var isChanging by remember { mutableStateOf(false) }
    val isBusy = isChanging || isGone
    var isAdding by remember { mutableStateOf(false) }
    var isInviting by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<GroupMember?>(null) }
    var isLeaving by remember { mutableStateOf(false) }

    fun change(
        onSuccess: () -> Unit = {},
        change: suspend GroupRuntime.() -> GroupCommandResult
    ) {
        isChanging = true
        viewModel.changeGroup(change) { result ->
            isChanging = false
            problem = result.message.takeUnless { result.success }
            if (result.success) onSuccess() else onLeaving(false)
        }
    }

    OverviewPage(title = R.string.group_info, onDismiss = onDismiss) {
        item(key = "hero") {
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
            PaperReveal(problem) { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.accentRed,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .easedTextHeight()
                )
            }
        }
        overviewSection("radar") {
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                CrewRadarRow(group, myFingerprint, onOpen = { showsRadar = true })
                PaperDivider(startInset = PaperRowIconInset)
                PaperRow(
                    title = stringResource(R.string.walkie_title),
                    leading = { PaperRowIcon(icon = PaperIcons.Radio) },
                    trailing = { RowChevron() },
                    onClick = { onOpenWalkieTalkie(WalkieTarget.Group(group.peerID, group.name)) }
                )
            }
        }
        overviewSection("media", media.takeIf { it.isNotEmpty() }) { shown ->
            SharedMediaStrip(shown, onShowAll = onShowSharedMedia)
        }
        overviewSection("members") {
            PaperSectionHeader(stringResource(R.string.group_members))
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                GroupMemberRows(
                    group = group,
                    myFingerprint = myFingerprint,
                    routes = routes,
                    hasRoutes = hasRoutes,
                    canManage = canManage,
                    canInvite = canInvite,
                    isBusy = isBusy,
                    onSetAdmin = { member, isAdmin ->
                        change { setAdmin(group.peerID, member.fingerprint, isAdmin) }
                    },
                    onRemove = { removing = it },
                    onOpen = onOpenMember,
                    onAdd = { isAdding = true },
                    onInvite = { isInviting = true }
                )
            }
        }
        overviewSection("leave") {
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                MuteRow(isMuted, onToggle = { viewModel.toggleConversationMuted(group.peerID) })
                PaperDivider(startInset = PaperRowIconInset)
                LeaveGroupRow(isEnabled = !isBusy, onClick = { isLeaving = true })
            }
        }
    }

    if (showsRadar) {
        CrewRadarSheet(
            group = group,
            myFingerprint = myFingerprint,
            accessPrompts = accessPrompts,
            onDismiss = { showsRadar = false },
            isOpen = !isGone
        )
    }
    if (isAdding) {
        AddMembersSheet(
            group = group,
            viewModel = viewModel,
            accessPrompts = accessPrompts,
            onAdd = { fingerprints ->
                change { invite(group.peerID, fingerprints) }
            },
            onDismiss = { isAdding = false }
        )
    }
    if (isInviting) {
        GroupInviteSheet(
            group = group,
            buildInvite = viewModel::buildGroupInvite,
            onDismiss = { isInviting = false },
            isOpen = canInvite && !isGone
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
            onConfirm = {
                onLeaving(true)
                change(onSuccess = onDismiss) { leave(group.peerID) }
            },
            onDismiss = { isLeaving = false }
        )
    }
}

/** The roster, with the ways to get someone into the group below it for who [canInvite]. */
@Composable
private fun GroupMemberRows(
    group: BitchatGroup,
    myFingerprint: String,
    routes: Map<String, MemberRoute>,
    /** Whether [routes] are loaded. */
    hasRoutes: Boolean,
    canManage: Boolean,
    canInvite: Boolean,
    /** A change is on its way or the group is gone, so the members cannot be managed right now. */
    isBusy: Boolean,
    onSetAdmin: (GroupMember, Boolean) -> Unit,
    onRemove: (GroupMember) -> Unit,
    onOpen: (GroupMember) -> Unit,
    onAdd: () -> Unit,
    onInvite: () -> Unit
) {
    key(hasRoutes) {
        PaperRevealRows(
            items = group.members.map { member ->
                GroupMemberState(
                    member = member,
                    isSelf = member.fingerprint == myFingerprint,
                    role = when {
                        member.fingerprint == group.creatorFingerprint -> R.string.group_creator
                        group.isAdmin(member.fingerprint) -> R.string.group_co_admin
                        else -> null
                    },
                    route = routes[member.fingerprint],
                    canManage = canManage &&
                        member.fingerprint != group.creatorFingerprint &&
                        member.fingerprint != myFingerprint,
                    isAdmin = group.isAdmin(member.fingerprint)
                )
            },
            itemKey = { it.member.fingerprint },
            dividerInset = GroupPersonDividerInset
        ) { state ->
            val member = state.member
            MemberRow(
                state = state,
                // A row that is closing is of someone who is no longer in the group.
                isEnabled = !isBusy && group.isMember(member.fingerprint),
                onSetAdmin = { isAdmin -> onSetAdmin(member, isAdmin) },
                onRemove = { onRemove(member) },
                onOpen = { onOpen(member) }
            )
        }
    }
    PaperReveal(canInvite) {
        Column {
            PaperDivider(startInset = GroupPersonDividerInset)
            MembersActionRow(
                title = R.string.group_add_members,
                icon = PaperIcons.UserPlus,
                onClick = onAdd
            )
            PaperDivider(startInset = GroupPersonDividerInset)
            MembersActionRow(
                title = R.string.group_invite_link,
                icon = PaperIcons.Link,
                onClick = onInvite
            )
        }
    }
}

@Composable
private fun LeaveGroupRow(isEnabled: Boolean, onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    PaperRow(
        title = stringResource(R.string.group_leave),
        titleColor = palette.accentRed,
        enabled = isEnabled,
        leading = { PaperRowIcon(icon = PaperIcons.LogOut, tint = palette.accentRed) },
        onClick = onClick
    )
}

/** What the row of a member shows, which one who is removed keeps until the row has closed. */
@Immutable
private data class GroupMemberState(
    val member: GroupMember,
    val isSelf: Boolean,
    @StringRes val role: Int?,
    val route: MemberRoute?,
    val canManage: Boolean,
    val isAdmin: Boolean
)

@Composable
private fun MemberRow(
    state: GroupMemberState,
    /** False while nothing about them can be changed. */
    isEnabled: Boolean,
    onSetAdmin: (Boolean) -> Unit,
    onRemove: () -> Unit,
    /** Opens their profile. There is none of ourselves here. */
    onOpen: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val member = state.member
    val isSelf = state.isSelf
    var isMenuOpen by remember { mutableStateOf(false) }
    val routeLabel = when (state.route) {
        MemberRoute.MESH -> R.string.group_route_mesh
        MemberRoute.NOSTR -> R.string.group_route_nostr
        MemberRoute.NONE, null -> null
    }
    val routeColor = when (state.route) {
        MemberRoute.MESH -> palette.accentGreen
        MemberRoute.NOSTR -> palette.accentPurple
        MemberRoute.NONE, null -> null
    }
    val details = listOfNotNull(state.role, routeLabel).map { stringResource(it) }
    GroupPersonRow(
        fingerprint = member.fingerprint,
        name = if (isSelf) stringResource(R.string.group_you, member.nickname) else member.nickname,
        avatarName = member.nickname,
        details = details.joinToString(" · "),
        detailDot = routeColor,
        isSelf = isSelf,
        modifier = if (isSelf) Modifier else Modifier.clickable(role = Role.Button, onClick = onOpen)
    ) {
        if (isSelf) return@GroupPersonRow
        PaperSwap(state.canManage, alignment = Alignment.CenterEnd) { hasMenu ->
            if (!hasMenu) {
                // As far from the edge as in the rows of the other cards.
                Box(Modifier.padding(end = 8.dp)) { RowChevron() }
                return@PaperSwap
            }
            val canChange = isEnabled && state.canManage
            Box {
                PaperIconButton(
                    icon = PaperIcons.EllipsisVertical,
                    contentDescription = stringResource(
                        R.string.cd_group_member_actions, member.nickname
                    ),
                    onClick = { isMenuOpen = true },
                    elevated = false,
                    enabled = canChange,
                    container = Color.Transparent,
                    tint = palette.inkMuted
                )
                PaperDropdownMenu(
                    expanded = isMenuOpen && canChange,
                    onDismissRequest = { isMenuOpen = false },
                    actions = listOf(
                        PaperMenuAction(
                            title = stringResource(
                                if (state.isAdmin) R.string.group_demote else R.string.group_make_admin
                            ),
                            icon = PaperIcons.ShieldCheck,
                            onClick = { onSetAdmin(!state.isAdmin) }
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
}

/** A way to get someone into the group, lined up with the people above it. */
@Composable
private fun MembersActionRow(@StringRes title: Int, icon: ImageVector, onClick: () -> Unit) {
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
            PaperRowIcon(icon = icon)
        }
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.bodyLarge,
            color = LocalPaperPalette.current.ink
        )
    }
}

/** Null until first loaded. */
@Composable
private fun memberRoutes(group: BitchatGroup?, viewModel: ChatViewModel): Map<String, MemberRoute>? {
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val sessions by viewModel.peerSessionStates.collectAsStateWithLifecycle()
    val routes by produceState<Map<String, MemberRoute>?>(null, group, connectedPeers, sessions) {
        value = group?.let { viewModel.groupMemberRoutes(it.peerID) }.orEmpty()
    }
    return routes
}
