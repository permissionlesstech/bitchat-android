package com.bitchat.android.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatAvatar
import com.bitchat.android.core.ui.component.polished.BitchatPrimaryButton
import com.bitchat.android.core.ui.component.polished.BitchatTextButton
import com.bitchat.android.core.ui.component.polished.BitchatTextField
import com.bitchat.android.core.ui.component.polished.GroupedDivider
import com.bitchat.android.core.ui.component.polished.GroupedHorizontalMargin
import com.bitchat.android.core.ui.component.polished.GroupedRow
import com.bitchat.android.core.ui.component.polished.GroupedSection
import com.bitchat.android.core.ui.component.polished.IconTile
import com.bitchat.android.core.ui.component.polished.StatusPill
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupCommandResult
import com.bitchat.android.groups.GroupContact
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.groups.MemberRoute
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.colorForPeer
import kotlinx.coroutines.delay

/** Avatar size of member and candidate rows. */
private val PersonAvatarSize = 40.dp

/** Divider inset that lines up with the text column after a [PersonAvatarSize] avatar. */
private val PersonDividerInset = 16.dp + PersonAvatarSize + 12.dp

/** Groups in the network sheet, and the way to start a new one. */
@Composable
internal fun GroupSection(
    groups: List<BitchatGroup>,
    myFingerprint: String,
    unreadConversationIDs: Set<String>,
    onGroupClick: (String) -> Unit,
    onNewGroup: () -> Unit,
    modifier: Modifier = Modifier
) {
    GroupedSection(modifier = modifier, title = stringResource(R.string.groups)) {
        groups.forEach { group ->
            GroupRow(
                group = group,
                isCreator = group.creatorFingerprint.equals(myFingerprint, ignoreCase = true),
                hasUnread = group.peerID in unreadConversationIDs,
                onClick = { onGroupClick(group.peerID) }
            )
            GroupedDivider(startInset = PersonDividerInset)
        }
        AddRow(R.string.group_new, onClick = onNewGroup)
    }
}

@Composable
private fun GroupRow(
    group: BitchatGroup,
    isCreator: Boolean,
    hasUnread: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalBitchatPalette.current
    val colors = MaterialTheme.colorScheme
    val memberCountLabel = pluralStringResource(
        R.plurals.group_member_count, group.members.size, group.members.size
    )
    val creatorLabel = stringResource(R.string.group_creator)
    val unreadLabel = stringResource(R.string.cd_unread_private_messages)
    val accessibilityDescription = buildList {
        add(group.name)
        add(memberCountLabel)
        if (isCreator) add(creatorLabel)
        if (hasUnread) add(unreadLabel)
    }.joinToString()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = accessibilityDescription
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        GroupAvatar(group = group, size = PersonAvatarSize)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = group.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (hasUnread) FontWeight.SemiBold else FontWeight.Normal,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (isCreator) "$creatorLabel · $memberCountLabel" else memberCountLabel,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (hasUnread) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(palette.accentOrange, CircleShape)
            )
        }
    }
}

@Composable
internal fun NewGroupSheet(viewModel: ChatViewModel, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var isCreating by remember { mutableStateOf(false) }
    val candidates = inviteCandidates(viewModel)

    GroupSheet(title = R.string.group_new, onDismiss = onDismiss) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = GroupedHorizontalMargin),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Live preview of the group's avatar while it is being named.
                BitchatAvatar(
                    name = name,
                    color = groupColor(name.ifBlank { "#" }),
                    size = 80.dp,
                    dimmed = name.isBlank()
                )
                BitchatTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        problem = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = stringResource(R.string.group_name_label),
                    placeholder = stringResource(R.string.group_name_hint),
                    isError = problem != null,
                    supportingText = problem ?: stringResource(R.string.group_create_explanation)
                )
            }
        }
        item {
            CandidateSection(
                title = R.string.group_add_members_optional,
                candidates = candidates,
                selected = selected,
                emptyText = R.string.group_no_candidates_create,
                onToggle = { selected = selected.toggled(it) }
            )
        }
        item {
            BitchatPrimaryButton(
                text = stringResource(R.string.group_create),
                onClick = {
                    isCreating = true
                    viewModel.createGroup(name, selected.toList()) { result ->
                        isCreating = false
                        if (result.success) onDismiss() else problem = result.message
                    }
                },
                enabled = name.isNotBlank() && !isCreating,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = GroupedHorizontalMargin)
            )
        }
    }
}

/** Members of a group, and for admins the ways to change who they are. */
@Composable
internal fun GroupInfoSheet(
    group: BitchatGroup,
    viewModel: ChatViewModel,
    onDismiss: () -> Unit
) {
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

    GroupSheet(title = R.string.group_info, onDismiss = onDismiss) {
        item { GroupHeader(group = group, problem = problem) }
        item {
            GroupedSection(
                title = stringResource(R.string.group_members),
                titleTrailing = {
                    Text(
                        text = "${group.members.size}/${BitchatGroup.MAX_MEMBERS}",
                        style = MaterialTheme.typography.labelMedium,
                        color = LocalBitchatPalette.current.textTertiary
                    )
                }
            ) {
                if (canManage && group.members.size < BitchatGroup.MAX_MEMBERS) {
                    AddRow(R.string.group_add_members, enabled = !isBusy) { isAdding = true }
                    GroupedDivider(startInset = PersonDividerInset)
                }
                group.members.forEachIndexed { index, member ->
                    if (index > 0) GroupedDivider(startInset = PersonDividerInset)
                    MemberRow(
                        member = member,
                        isSelf = member.fingerprint == myFingerprint,
                        role = when {
                            member.fingerprint == group.creatorFingerprint -> R.string.group_creator
                            group.isAdmin(member.fingerprint) -> R.string.group_co_admin
                            else -> null
                        },
                        isCreator = member.fingerprint == group.creatorFingerprint,
                        route = routes[member.fingerprint],
                        canManage = canManage && !isBusy &&
                            member.fingerprint != group.creatorFingerprint &&
                            member.fingerprint != myFingerprint,
                        isAdmin = group.isAdmin(member.fingerprint),
                        onSetAdmin = { isAdmin ->
                            change { setAdmin(group.peerID, member.fingerprint, isAdmin) }
                        },
                        onRemove = { removing = member }
                    )
                }
            }
        }
        item {
            GroupedSection {
                GroupedRow(
                    title = stringResource(R.string.group_leave),
                    titleColor = MaterialTheme.colorScheme.error,
                    enabled = !isBusy,
                    leading = {
                        IconTile(
                            icon = Icons.AutoMirrored.Outlined.Logout,
                            color = MaterialTheme.colorScheme.error
                        )
                    },
                    onClick = { isLeaving = true }
                )
            }
        }
    }

    if (isAdding) {
        AddMembersSheet(
            group = group,
            viewModel = viewModel,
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

/** Big avatar, name and member summary at the top of the group info sheet. */
@Composable
private fun GroupHeader(group: BitchatGroup, problem: String?) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = GroupedHorizontalMargin),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        GroupAvatar(group = group, size = 88.dp)
        Text(
            text = "#${group.name}",
            style = MaterialTheme.typography.headlineSmall,
            color = colors.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp)
        )
        StatusPill(
            text = stringResource(
                R.string.group_members_summary,
                group.members.size,
                BitchatGroup.MAX_MEMBERS
            ),
            color = colors.primary,
            leading = {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(12.dp)
                )
            }
        )
        problem?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = colors.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun AddMembersSheet(
    group: BitchatGroup,
    viewModel: ChatViewModel,
    onAdd: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    var selected by remember { mutableStateOf(emptySet<String>()) }
    val candidates = inviteCandidates(viewModel)?.filterNot { group.isMember(it.fingerprint) }
    GroupSheet(title = R.string.group_add_members, onDismiss = onDismiss) {
        item {
            CandidateSection(
                title = null,
                candidates = candidates,
                selected = selected,
                emptyText = R.string.group_no_candidates,
                onToggle = { selected = selected.toggled(it) }
            )
        }
        item {
            BitchatPrimaryButton(
                text = stringResource(R.string.group_add_selected),
                onClick = { onAdd(selected.toList()) },
                enabled = selected.isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = GroupedHorizontalMargin)
            )
        }
    }
}

@Composable
private fun MemberRow(
    member: GroupMember,
    isSelf: Boolean,
    @StringRes role: Int?,
    isCreator: Boolean,
    route: MemberRoute?,
    canManage: Boolean,
    isAdmin: Boolean,
    onSetAdmin: (Boolean) -> Unit,
    onRemove: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    var isMenuOpen by remember { mutableStateOf(false) }
    PersonRow(
        name = if (isSelf) stringResource(R.string.group_you, member.nickname) else member.nickname,
        avatarColor = memberColor(member.nickname, member.nostrPubkeyHex),
        pills = {
            role?.let {
                StatusPill(
                    text = stringResource(it),
                    color = if (isCreator) colors.primary else colors.onSurfaceVariant
                )
            }
            RoutePill(route)
        }
    ) {
        if (!canManage) return@PersonRow
        Box {
            IconButton(onClick = { isMenuOpen = true }) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = stringResource(
                        R.string.cd_group_member_actions, member.nickname
                    ),
                    tint = palette.textTertiary
                )
            }
            DropdownMenu(
                expanded = isMenuOpen,
                onDismissRequest = { isMenuOpen = false },
                containerColor = colors.surfaceContainerHigh,
                shape = MaterialTheme.shapes.medium
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(
                                if (isAdmin) R.string.group_demote else R.string.group_make_admin
                            ),
                            style = MaterialTheme.typography.bodyLarge
                        )
                    },
                    onClick = {
                        isMenuOpen = false
                        onSetAdmin(!isAdmin)
                    }
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.group_remove),
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.error
                        )
                    },
                    onClick = {
                        isMenuOpen = false
                        onRemove()
                    }
                )
            }
        }
    }
}

/** How a member or candidate is currently reachable, colour-coded by transport. */
@Composable
private fun RoutePill(route: MemberRoute?) {
    when (route) {
        MemberRoute.MESH -> StatusPill(
            text = stringResource(R.string.group_route_mesh),
            color = MaterialTheme.colorScheme.primary
        )
        MemberRoute.NOSTR -> StatusPill(
            text = stringResource(R.string.group_route_nostr),
            color = LocalBitchatPalette.current.accentPurple
        )
        MemberRoute.NONE, null -> Unit
    }
}

@Composable
private fun CandidateSection(
    @StringRes title: Int?,
    /** Null while loading. */
    candidates: List<GroupContact>?,
    selected: Set<String>,
    @StringRes emptyText: Int,
    onToggle: (String) -> Unit
) {
    val sectionTitle = title?.let { stringResource(it) }
    when {
        candidates == null -> GroupedSection(title = sectionTitle) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        candidates.isEmpty() -> GroupedSection(title = sectionTitle) {
            Text(
                text = stringResource(emptyText),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp)
            )
        }
        else -> GroupedSection(
            title = sectionTitle,
            titleTrailing = if (selected.isNotEmpty()) {
                {
                    Text(
                        text = "${selected.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            } else {
                null
            }
        ) {
            candidates.forEachIndexed { index, candidate ->
                if (index > 0) GroupedDivider(startInset = PersonDividerInset)
                val isSelected = candidate.fingerprint in selected
                PersonRow(
                    name = candidate.nickname,
                    avatarColor = memberColor(candidate.nickname, candidate.nostrPubkeyHex),
                    pills = {
                        RoutePill(if (candidate.isOnMesh) MemberRoute.MESH else MemberRoute.NOSTR)
                    },
                    modifier = Modifier.toggleable(
                        value = isSelected,
                        role = Role.Checkbox,
                        onValueChange = { onToggle(candidate.fingerprint) }
                    )
                ) {
                    SelectionIndicator(isSelected)
                }
            }
        }
    }
}

/** Round, messenger-style selection mark. Decorative: the row carries the checkbox semantics. */
@Composable
private fun SelectionIndicator(isSelected: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .padding(end = 4.dp)
            .size(24.dp)
            .clip(CircleShape)
            .then(
                if (isSelected) {
                    Modifier.background(colors.primary)
                } else {
                    Modifier.border(1.5.dp, LocalBitchatPalette.current.textTertiary, CircleShape)
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (isSelected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = colors.onPrimary,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonRow(
    name: String,
    avatarColor: Color,
    modifier: Modifier = Modifier,
    pills: @Composable () -> Unit,
    trailing: @Composable () -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        BitchatAvatar(name = name, color = avatarColor, size = PersonAvatarSize)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) { pills() }
        }
        trailing()
    }
}

@Composable
private fun AddRow(@StringRes label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(PersonAvatarSize)
                .clip(CircleShape)
                .background(colors.primary.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(22.dp)
            )
        }
        Text(
            text = stringResource(label),
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) colors.primary else colors.onSurface.copy(alpha = 0.38f)
        )
    }
}

@Composable
private fun ConfirmationDialog(
    title: String,
    text: String,
    @StringRes confirm: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = LocalBitchatPalette.current.card,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            BitchatTextButton(
                text = stringResource(confirm),
                color = MaterialTheme.colorScheme.error,
                onClick = {
                    onDismiss()
                    onConfirm()
                }
            )
        },
        dismissButton = {
            BitchatTextButton(
                text = stringResource(android.R.string.cancel),
                color = MaterialTheme.colorScheme.onSurface,
                onClick = onDismiss
            )
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GroupSheet(
    @StringRes title: Int,
    onDismiss: () -> Unit,
    content: LazyListScope.() -> Unit
) {
    BitchatBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxSize()) {
            BitchatSheetTopBar(
                title = { BitchatSheetTitle(text = stringResource(title)) },
                onClose = onDismiss
            )
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp),
                content = content
            )
        }
    }
}

@Composable
private fun GroupAvatar(group: BitchatGroup, size: Dp) {
    BitchatAvatar(name = group.name, color = groupColor(group.name), size = size)
}

/**
 * A group's avatar colour, derived from its name the same way peers get theirs, so the preview
 * shown while naming a new group matches the avatar it ends up with.
 */
@Composable
private fun groupColor(seed: String): Color =
    colorForPeer(PeerIdentity.nickname(seed), LocalBitchatPalette.current)

/** A person's colour: their Nostr identity when known, so it matches their chat colour. */
@Composable
private fun memberColor(nickname: String, nostrPubkeyHex: String?): Color {
    val identity = nostrPubkeyHex?.takeIf { it.isNotBlank() }?.let(PeerIdentity::nostr)
        ?: PeerIdentity.nickname(nickname)
    return colorForPeer(identity, LocalBitchatPalette.current)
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

private fun Set<String>.toggled(item: String): Set<String> =
    if (item in this) this - item else this + item

private const val ROUTE_REFRESH_MS = 2_000L
