package com.bitchat.android.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupCommandResult
import com.bitchat.android.groups.GroupContact
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.groups.MemberRoute
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalBitchatPalette
import kotlinx.coroutines.delay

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
    val colorScheme = MaterialTheme.colorScheme
    Column(modifier = modifier) {
        SheetIconSectionHeader(
            iconRes = R.drawable.ic_spec_people,
            title = stringResource(R.string.groups)
        )
        GroupCard(modifier = Modifier.padding(top = 10.dp)) {
            groups.forEach { group ->
                GroupRow(
                    group = group,
                    isCreator = group.creatorFingerprint.equals(myFingerprint, ignoreCase = true),
                    hasUnread = group.peerID in unreadConversationIDs,
                    colorScheme = colorScheme,
                    onClick = { onGroupClick(group.peerID) }
                )
                SheetCardDivider()
            }
            AddRow(R.string.group_new, onNewGroup)
        }
    }
}

@Composable
private fun GroupRow(
    group: BitchatGroup,
    isCreator: Boolean,
    hasUnread: Boolean,
    colorScheme: ColorScheme,
    onClick: () -> Unit
) {
    val palette = LocalBitchatPalette.current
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
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = SheetRowHorizontal, vertical = SheetRowVertical)
            .semantics(mergeDescendants = true) {
                contentDescription = accessibilityDescription
            },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(SheetRowLeadingSlot),
            contentAlignment = Alignment.Center
        ) {
            if (hasUnread) {
                Box(
                    modifier = Modifier
                        .size(SheetRowSelectedDot)
                        .background(palette.accentOrange, CircleShape)
                )
            } else {
                Text(
                    text = "#",
                    fontFamily = BitchatFontFamily,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textTertiary
                )
            }
        }
        Spacer(modifier = Modifier.width(SheetRowLeadingGutter))
        Text(
            text = group.name,
            fontFamily = BitchatFontFamily,
            fontSize = 14.sp,
            color = colorScheme.onSurface,
            fontWeight = if (hasUnread) FontWeight.SemiBold else FontWeight.Medium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = if (isCreator) "$creatorLabel · $memberCountLabel" else memberCountLabel,
            fontFamily = BitchatFontFamily,
            fontSize = 12.sp,
            color = palette.textTertiary,
            maxLines = 1
        )
    }
}

/** Says above the composer how a message to this group would travel right now. */
@Composable
internal fun GroupEncryptionCaption(group: BitchatGroup?, viewModel: ChatViewModel) {
    val palette = LocalBitchatPalette.current
    val routes = memberRoutes(group, viewModel).values
    val isRelayConnected = isRelayConnected()
    val onMesh = routes.count { it == MemberRoute.MESH }
    val viaNostr = routes.count { it == MemberRoute.NOSTR }
    val text = when {
        routes.isEmpty() -> stringResource(R.string.group_caption_encrypted)
        viaNostr > 0 && !isRelayConnected && onMesh == 0 ->
            stringResource(R.string.group_caption_waiting_for_relay)
        onMesh > 0 && viaNostr > 0 && isRelayConnected ->
            stringResource(R.string.group_caption_mesh_and_nostr, onMesh, viaNostr)
        onMesh > 0 -> stringResource(R.string.group_caption_mesh, onMesh)
        viaNostr > 0 -> stringResource(R.string.group_caption_nostr, viaNostr)
        else -> stringResource(R.string.group_caption_offline)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_spec_lock),
            contentDescription = null,
            modifier = Modifier.size(12.dp),
            tint = palette.accentOrange
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = palette.accentOrange
        )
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
                modifier = Modifier.padding(horizontal = AboutHorizontalPadding),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        problem = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { BodyText(stringResource(R.string.group_name_label)) },
                    placeholder = { BodyText(stringResource(R.string.group_name_hint)) },
                    singleLine = true,
                    isError = problem != null,
                    supportingText = problem?.let { { BodyText(it) } },
                    shape = RoundedCornerShape(14.dp)
                )
                SecondaryText(stringResource(R.string.group_create_explanation))
            }
        }
        item {
            GroupHeading(R.string.group_add_members_optional)
            CandidateList(
                candidates = candidates,
                selected = selected,
                emptyText = R.string.group_no_candidates_create,
                onToggle = { selected = selected.toggled(it) }
            )
        }
        item {
            Button(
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
                    .padding(AboutHorizontalPadding)
            ) {
                BodyText(stringResource(R.string.group_create))
            }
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
        item {
            Column(
                modifier = Modifier.padding(horizontal = AboutHorizontalPadding),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "#${group.name}",
                    fontFamily = BitchatFontFamily,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                SecondaryText(
                    stringResource(
                        R.string.group_members_summary,
                        group.members.size,
                        BitchatGroup.MAX_MEMBERS
                    )
                )
                problem?.let { BodyText(it, color = MaterialTheme.colorScheme.error) }
            }
        }
        item {
            GroupHeading(R.string.group_members)
            GroupCard {
                group.members.forEachIndexed { index, member ->
                    if (index > 0) SheetCardDivider()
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
                        onSetAdmin = { isAdmin ->
                            change { setAdmin(group.peerID, member.fingerprint, isAdmin) }
                        },
                        onRemove = { removing = member }
                    )
                }
                if (canManage && group.members.size < BitchatGroup.MAX_MEMBERS) {
                    SheetCardDivider()
                    AddRow(R.string.group_add_members) { isAdding = true }
                }
            }
        }
        item {
            TextButton(
                onClick = { isLeaving = true },
                enabled = !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(AboutHorizontalPadding)
            ) {
                BodyText(
                    stringResource(R.string.group_leave),
                    color = MaterialTheme.colorScheme.error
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
            CandidateList(
                candidates = candidates,
                selected = selected,
                emptyText = R.string.group_no_candidates,
                onToggle = { selected = selected.toggled(it) }
            )
        }
        item {
            Button(
                onClick = { onAdd(selected.toList()) },
                enabled = selected.isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(AboutHorizontalPadding)
            ) {
                BodyText(stringResource(R.string.group_add_selected))
            }
        }
    }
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
    onRemove: () -> Unit
) {
    var isMenuOpen by remember { mutableStateOf(false) }
    val routeLabel = when (route) {
        MemberRoute.MESH -> R.string.group_route_mesh
        MemberRoute.NOSTR -> R.string.group_route_nostr
        MemberRoute.NONE, null -> null
    }
    val details = listOfNotNull(role, routeLabel).map { stringResource(it) }
    PersonRow(
        name = if (isSelf) stringResource(R.string.group_you, member.nickname) else member.nickname,
        details = details.joinToString(" · ")
    ) {
        if (!canManage) return@PersonRow
        Box {
            IconButton(onClick = { isMenuOpen = true }) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = stringResource(
                        R.string.cd_group_member_actions, member.nickname
                    )
                )
            }
            DropdownMenu(expanded = isMenuOpen, onDismissRequest = { isMenuOpen = false }) {
                DropdownMenuItem(
                    text = {
                        BodyText(
                            stringResource(
                                if (isAdmin) R.string.group_demote else R.string.group_make_admin
                            )
                        )
                    },
                    onClick = {
                        isMenuOpen = false
                        onSetAdmin(!isAdmin)
                    }
                )
                DropdownMenuItem(
                    text = {
                        BodyText(
                            stringResource(R.string.group_remove),
                            color = MaterialTheme.colorScheme.error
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

@Composable
private fun CandidateList(
    /** Null while loading. */
    candidates: List<GroupContact>?,
    selected: Set<String>,
    @StringRes emptyText: Int,
    onToggle: (String) -> Unit
) {
    if (candidates == null) return
    if (candidates.isEmpty()) {
        SecondaryText(
            stringResource(emptyText),
            modifier = Modifier.padding(horizontal = AboutHorizontalPadding)
        )
        return
    }
    GroupCard {
        candidates.forEachIndexed { index, candidate ->
            if (index > 0) SheetCardDivider()
            val isSelected = candidate.fingerprint in selected
            PersonRow(
                name = candidate.nickname,
                details = stringResource(
                    if (candidate.isOnMesh) R.string.group_route_mesh else R.string.group_route_nostr
                ),
                modifier = Modifier.toggleable(
                    value = isSelected,
                    role = Role.Checkbox,
                    onValueChange = { onToggle(candidate.fingerprint) }
                )
            ) {
                Checkbox(checked = isSelected, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun PersonRow(
    name: String,
    details: String,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .padding(horizontal = SheetRowHorizontal, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                fontFamily = BitchatFontFamily,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (details.isNotEmpty()) SecondaryText(details)
        }
        trailing()
    }
}

@Composable
private fun AddRow(@StringRes label: Int, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = SheetRowHorizontal, vertical = SheetRowVertical),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Filled.Add,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(SheetRowLeadingSlot)
        )
        Spacer(modifier = Modifier.width(SheetRowLeadingGutter))
        BodyText(stringResource(label), color = MaterialTheme.colorScheme.primary)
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
        title = { Text(title, fontFamily = BitchatFontFamily) },
        text = { BodyText(text) },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onConfirm()
                }
            ) {
                BodyText(stringResource(confirm), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                BodyText(stringResource(android.R.string.cancel))
            }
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
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
                content = content
            )
        }
    }
}

@Composable
private fun GroupHeading(@StringRes title: Int) {
    Text(
        text = stringResource(title),
        fontFamily = BitchatFontFamily,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(bottom = 10.dp)
    )
}

@Composable
private fun GroupCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AboutHorizontalPadding),
        color = MaterialTheme.colorScheme.surface,
        shape = AboutCardShape
    ) {
        Column { content() }
    }
}

@Composable
private fun BodyText(
    text: String,
    color: Color = Color.Unspecified
) {
    Text(text = text, fontFamily = BitchatFontFamily, fontSize = 14.sp, color = color)
}

@Composable
private fun SecondaryText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        fontFamily = BitchatFontFamily,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant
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

@Composable
private fun isRelayConnected(): Boolean {
    val context = LocalContext.current
    val manager = remember { NostrRelayManager.getInstance(context) }
    val relays by manager.relays.collectAsStateWithLifecycle()
    return manager.isDirectMessageRelayConnected(relays)
}

private fun Set<String>.toggled(item: String): Set<String> =
    if (item in this) this - item else this + item

private const val ROUTE_REFRESH_MS = 2_000L
