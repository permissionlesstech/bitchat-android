package com.bitchat.android.ui.groups

import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.chat.NearbyOffCard
import com.bitchat.android.ui.crew.CrewRadarRow
import com.bitchat.android.ui.crew.CrewRadarSheet
import com.bitchat.android.ui.invite.GroupInviteSheet
import com.bitchat.android.ui.people.AvatarMember
import com.bitchat.android.ui.people.GroupAvatar
import com.bitchat.android.ui.people.MuteRow
import com.bitchat.android.ui.people.OverviewAvatarSize
import com.bitchat.android.ui.people.OverviewHero
import com.bitchat.android.ui.people.OverviewPage
import com.bitchat.android.ui.people.PeerAvatar
import com.bitchat.android.ui.people.PeerAvatarSize
import com.bitchat.android.ui.people.SharedMediaStrip
import com.bitchat.android.ui.people.groupAvatarMembers
import com.bitchat.android.ui.people.groupMemberColor
import com.bitchat.android.ui.people.overviewSection
import com.bitchat.android.ui.people.rememberIsMuted
import com.bitchat.android.ui.people.rememberSharedMedia
import com.bitchat.android.ui.settings.RowChevron
import androidx.compose.runtime.key
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealRows
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import androidx.compose.ui.zIndex
import com.bitchat.android.core.ui.component.sheet.rememberTopBarAlpha
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.saveable.listSaver
import androidx.annotation.StringRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.easedTextHeight
import com.bitchat.android.core.ui.component.paper.paperTextFieldColors
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupCommandResult
import com.bitchat.android.groups.GroupContact
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.groups.MemberRoute
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.walkie.WalkieTarget
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.android.ui.theme.PaperType
import kotlinx.coroutines.delay

/** Divider inset for rows led by a [PeerAvatar]. */
private val GroupPersonDividerInset = PaperSpacing.Card + PeerAvatarSize + 12.dp

private val StringSetSaver = listSaver<Set<String>, String>(
    save = { it.toList() },
    restore = { it.toSet() }
)

@Composable
internal fun NewGroupSheet(
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    /** The group is there and its chat opens. The sheet has yet to slide away. */
    onCreated: () -> Unit,
    onDismiss: () -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable(stateSaver = StringSetSaver) { mutableStateOf(emptySet<String>()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var isCreating by remember { mutableStateOf(false) }
    var isDone by remember { mutableStateOf(false) }
    val candidates = inviteCandidates(viewModel)?.filterNot { it.isInviteReply }
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val palette = LocalPaperPalette.current

    fun create() {
        if (name.isBlank() || isCreating || isDone) return
        isCreating = true
        viewModel.createGroup(name, selected.toList()) { result ->
            isCreating = false
            if (result.success) {
                isDone = true
                onCreated()
            } else {
                problem = result.message
            }
        }
    }

    GroupSheet(
        title = R.string.group_new,
        onDismiss = onDismiss,
        isOpen = !isDone,
        bottomBar = {
            GroupSheetButton(
                text = stringResource(R.string.group_create_action),
                isEnabled = name.isNotBlank() && !isCreating && !isDone,
                onClick = ::create
            )
        }
    ) {
        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // The group's own avatar, taking shape as it gets a name and members.
                GroupAvatar(
                    name = name,
                    color = palette.inkMuted,
                    members = selected.mapNotNull { fingerprint ->
                        candidates?.firstOrNull { it.fingerprint == fingerprint }?.let {
                            AvatarMember(it.nickname, groupMemberColor(fingerprint, palette))
                        }
                    } + AvatarMember(nickname, palette.accentOrange),
                    size = OverviewAvatarSize,
                    modifier = Modifier.clearAndSetSemantics { }
                )
                val nameLabel = stringResource(R.string.group_name_hint)
                Column {
                    OutlinedTextField(
                        value = name,
                        onValueChange = {
                            name = it
                            problem = null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                contentDescription = nameLabel
                                problem?.let { error(it) }
                            },
                        placeholder = { Text(nameLabel) },
                        singleLine = true,
                        isError = problem != null,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = { create() }),
                        textStyle = MaterialTheme.typography.bodyLarge,
                        colors = paperTextFieldColors(),
                        shape = PaperShapes.CardSmall
                    )
                    // Not the field's supporting text, whose room comes and goes in one frame. The
                    // field itself says it to screen readers.
                    PaperReveal(problem) { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.accentRed,
                            modifier = Modifier
                                .padding(start = 16.dp, end = 16.dp, top = 4.dp)
                                .clearAndSetSemantics { }
                        )
                    }
                }
                SecondaryText(
                    text = stringResource(R.string.group_create_explanation),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
            }
        }
        item {
            GroupHeading(
                if (selected.isEmpty()) R.string.group_add_members_optional
                else R.string.group_add_members,
                count = selected.size
            )
            NearbyOffCard(accessPrompts, Modifier.padding(bottom = 12.dp))
            CandidateList(
                candidates = candidates,
                selected = selected,
                emptyText = R.string.group_no_candidates_create,
                onToggle = { selected = selected.toggled(it) }
            )
        }
    }
}

/** The one action a group sheet leads up to, always in reach below its list. */
@Composable
private fun GroupSheetButton(text: String, isEnabled: Boolean, onClick: () -> Unit) {
    PaperButton(
        text = text,
        onClick = onClick,
        enabled = isEnabled,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PaperSpacing.Screen, vertical = 12.dp)
    )
}

/** Section label with the number of people picked so far beside it. */
@Composable
private fun GroupHeading(@StringRes title: Int, count: Int) {
    PaperSectionHeader(
        text = stringResource(title),
        trailing = if (count == 0) null else {
            { MonoLabel(text = count.toString(), style = PaperType.monoSection) }
        }
    )
}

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
                            onSetAdmin = { isAdmin ->
                                change { setAdmin(group.peerID, member.fingerprint, isAdmin) }
                            },
                            onRemove = { removing = member },
                            onOpen = { onOpenMember(member) }
                        )
                    }
                }
                PaperReveal(canInvite) {
                    Column {
                        PaperDivider(startInset = GroupPersonDividerInset)
                        MembersActionRow(
                            title = R.string.group_add_members,
                            icon = PaperIcons.UserPlus,
                            onClick = { isAdding = true }
                        )
                        PaperDivider(startInset = GroupPersonDividerInset)
                        MembersActionRow(
                            title = R.string.group_invite_link,
                            icon = PaperIcons.Link,
                            onClick = { isInviting = true }
                        )
                    }
                }
            }
        }
        overviewSection("leave") {
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                MuteRow(isMuted, onToggle = { viewModel.toggleConversationMuted(group.peerID) })
                PaperDivider(startInset = PaperRowIconInset)
                PaperRow(
                    title = stringResource(R.string.group_leave),
                    titleColor = palette.accentRed,
                    enabled = !isBusy,
                    leading = { PaperRowIcon(icon = PaperIcons.LogOut, tint = palette.accentRed) },
                    onClick = { isLeaving = true }
                )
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

@Composable
private fun AddMembersSheet(
    group: BitchatGroup,
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    onAdd: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    var selected by rememberSaveable(stateSaver = StringSetSaver) { mutableStateOf(emptySet<String>()) }
    var isDone by remember { mutableStateOf(false) }
    val everyone = inviteCandidates(viewModel)?.filterNot { group.isMember(it.fingerprint) }
    val replies = everyone?.filter { it.isInviteReply }?.ifEmpty { null }
    val candidates = everyone?.filterNot { it.isInviteReply }
    GroupSheet(
        title = R.string.group_add_members,
        onDismiss = onDismiss,
        isOpen = !isDone,
        bottomBar = {
            GroupSheetButton(
                text = stringResource(R.string.group_add_selected),
                isEnabled = selected.isNotEmpty() && !isDone,
                onClick = {
                    isDone = true
                    onAdd(selected.toList())
                }
            )
        }
    ) {
        item {
            NearbyOffCard(accessPrompts, Modifier.padding(bottom = 12.dp))
            // Apart from the people we know, because they chose their name themselves.
            PaperReveal(replies) { shown ->
                Column(modifier = Modifier.padding(bottom = PaperSpacing.Group)) {
                    PaperSectionHeader(stringResource(R.string.group_invite_replies))
                    CandidateList(
                        candidates = shown,
                        selected = selected,
                        emptyText = R.string.group_no_candidates,
                        onToggle = { selected = selected.toggled(it) }
                    )
                }
            }
            CandidateList(
                candidates = candidates,
                selected = selected,
                emptyText = R.string.group_no_candidates,
                onToggle = { selected = selected.toggled(it) }
            )
        }
    }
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
    PersonRow(
        fingerprint = member.fingerprint,
        name = if (isSelf) stringResource(R.string.group_you, member.nickname) else member.nickname,
        avatarName = member.nickname,
        details = details.joinToString(" · "),
        detailDot = routeColor,
        isSelf = isSelf,
        modifier = if (isSelf) Modifier else Modifier.clickable(role = Role.Button, onClick = onOpen)
    ) {
        if (isSelf) return@PersonRow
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

@Composable
internal fun CandidateList(
    /** Null while loading. */
    candidates: List<GroupContact>?,
    selected: Set<String>,
    @StringRes emptyText: Int,
    onToggle: (String) -> Unit
) {
    val palette = LocalPaperPalette.current
    PaperSwap(candidates, contentKey = { it?.isNotEmpty() }) { shown ->
        PaperCard(modifier = Modifier.fillMaxWidth()) {
            when {
                shown == null -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = palette.inkMuted,
                        trackColor = palette.sunken,
                        strokeWidth = 2.dp
                    )
                }
                shown.isEmpty() -> Row(
                    modifier = Modifier.padding(PaperSpacing.Card),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PaperRowIcon(icon = PaperIcons.UserPlus, tint = palette.inkMuted)
                    SecondaryText(stringResource(emptyText), modifier = Modifier.weight(1f))
                }
                else -> PaperRevealRows(
                    items = shown,
                    itemKey = { it.fingerprint },
                    dividerInset = GroupPersonDividerInset
                ) { candidate ->
                    val isSelected = candidate.fingerprint in selected
                    PersonRow(
                        fingerprint = candidate.fingerprint,
                        name = candidate.nickname,
                        details = stringResource(
                            if (candidate.isOnMesh) R.string.group_route_mesh else R.string.group_route_nostr
                        ),
                        detailDot = if (candidate.isOnMesh) palette.accentGreen else palette.accentPurple,
                        modifier = Modifier.toggleable(
                            value = isSelected,
                            // Not someone who has just gone, whose row is closing.
                            enabled = candidates.orEmpty().any { it.fingerprint == candidate.fingerprint },
                            role = Role.Checkbox,
                            onValueChange = { onToggle(candidate.fingerprint) }
                        )
                    ) {
                        PaperCheckMark(checked = isSelected)
                    }
                }
            }
        }
    }
}

/**
 * A round selection mark: an empty hairline ring, or an ink disc with a check. Purely visual; the
 * enclosing row carries the checkbox semantics.
 */
@Composable
private fun PaperCheckMark(checked: Boolean) {
    val palette = LocalPaperPalette.current
    Box(
        modifier = Modifier
            .padding(end = 4.dp)
            .size(24.dp)
            .border(1.5.dp, palette.inkFaint.copy(alpha = 0.6f), CircleShape)
    ) {
        // Grows over the ring and hides it.
        PaperReveal(checked, style = PaperRevealStyle.Overlay) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .background(palette.action, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = PaperIcons.Check,
                    contentDescription = null,
                    tint = palette.onAction,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/** A person in a group list, in the colour they have in chat. */
@Composable
private fun PersonRow(
    fingerprint: String,
    name: String,
    details: String,
    modifier: Modifier = Modifier,
    avatarName: String = name,
    detailDot: Color? = null,
    isSelf: Boolean = false,
    trailing: @Composable () -> Unit
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .padding(start = PaperSpacing.Card, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PeerAvatar(
            name = avatarName,
            color = if (isSelf) palette.accentOrange else groupMemberColor(fingerprint, palette),
            modifier = Modifier.clearAndSetSemantics { }
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            PaperReveal(details.ifEmpty { null }) { shown ->
                Row(
                    modifier = Modifier.padding(top = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PaperReveal(detailDot, style = PaperRevealStyle.Inline) { color ->
                        PaperDot(color = color, modifier = Modifier.padding(end = 6.dp), size = 6.dp)
                    }
                    PaperSwap(shown) { MonoLabel(text = it) }
                }
            }
        }
        trailing()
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

@Composable
internal fun ConfirmationDialog(
    title: String,
    text: String,
    @StringRes confirm: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    @StringRes dismiss: Int = android.R.string.cancel,
    confirmStyle: PaperButtonStyle = PaperButtonStyle.Destructive
) {
    PaperAlertDialog(
        onDismissRequest = onDismiss,
        title = title,
        text = text,
        confirm = PaperDialogAction(
            text = stringResource(confirm),
            onClick = {
                onDismiss()
                onConfirm()
            },
            style = confirmStyle
        ),
        dismiss = PaperDialogAction(
            text = stringResource(dismiss),
            onClick = onDismiss,
            style = PaperButtonStyle.Text
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GroupSheet(
    @StringRes title: Int,
    onDismiss: () -> Unit,
    isOpen: Boolean = true,
    /** Stays below the list, above the keyboard. */
    bottomBar: (@Composable () -> Unit)? = null,
    content: LazyListScope.() -> Unit
) {
    BitchatBottomSheet(
        onDismissRequest = onDismiss,
        isOpen = isOpen,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
    ) {
        TitledList(title, onDismiss, bottomBar, content = content)
    }
}

/**
 * The bar and the list of a page or sheet about one thing. The list runs on behind the navigation
 * bar, unless [bottomBar] stays below it.
 */
@Composable
internal fun TitledList(
    @StringRes title: Int,
    onDismiss: () -> Unit,
    bottomBar: (@Composable () -> Unit)? = null,
    /** Zero for items that bring their own gaps. */
    itemSpacing: Dp = PaperSpacing.Group,
    content: LazyListScope.() -> Unit
) {
    val listState = rememberLazyListState()
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    TitledColumn(title, onDismiss, barAlpha = rememberTopBarAlpha(listState)) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(
                start = PaperSpacing.Screen,
                end = PaperSpacing.Screen,
                top = 8.dp,
                bottom = 32.dp + if (bottomBar == null) navigationBar else 0.dp
            ),
            verticalArrangement = Arrangement.spacedBy(itemSpacing),
            content = content
        )
        if (bottomBar != null) {
            Box(Modifier.windowInsetsPadding(WindowInsets.navigationBars)) { bottomBar() }
        }
    }
}

/** The bar of a page or sheet about one thing, over the [content] that scrolls under it. */
@Composable
internal fun TitledColumn(
    @StringRes title: Int,
    onDismiss: () -> Unit,
    barAlpha: Float,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        BitchatSheetTopBar(
            title = { BitchatSheetTitle(text = stringResource(title)) },
            onClose = onDismiss,
            backgroundAlpha = barAlpha,
            modifier = Modifier.zIndex(1f)
        )
        content()
    }
}

/** [rememberTopBarAlpha] for what is no list. */
@Composable
internal fun rememberTopBarAlpha(isScrolled: () -> Boolean): Float {
    val isUnderBar by remember { derivedStateOf(isScrolled) }
    return animateFloatAsState(
        targetValue = if (isUnderBar) 1f else 0f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "topBarAlpha"
    ).value
}

@Composable
internal fun SecondaryText(
    text: String,
    modifier: Modifier = Modifier,
    textAlign: TextAlign? = null
) {
    Text(
        text = text,
        textAlign = textAlign,
        modifier = modifier,
        style = MaterialTheme.typography.bodyMedium,
        color = LocalPaperPalette.current.inkMuted
    )
}

/** Null until first loaded. Refreshes while shown, because opening sessions takes a moment. */
@Composable
private fun inviteCandidates(viewModel: ChatViewModel): List<GroupContact>? {
    val candidates by produceState<List<GroupContact>?>(initialValue = null) {
        while (true) {
            value = viewModel.groupInviteCandidates()
            delay(ROUTE_REFRESH_MS)
        }
    }
    return candidates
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

private fun Set<String>.toggled(item: String): Set<String> =
    if (item in this) this - item else this + item

private const val ROUTE_REFRESH_MS = 2_000L
