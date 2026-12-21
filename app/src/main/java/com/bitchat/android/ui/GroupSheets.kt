package com.bitchat.android.ui

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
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
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import kotlinx.coroutines.delay

@Composable
internal fun NewGroupSheet(viewModel: ChatViewModel, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var isCreating by remember { mutableStateOf(false) }
    val candidates = inviteCandidates(viewModel)
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val palette = LocalBitchatPalette.current

    fun create() {
        if (name.isBlank() || isCreating) return
        isCreating = true
        viewModel.createGroup(name, selected.toList()) { result ->
            isCreating = false
            if (result.success) onDismiss() else problem = result.message
        }
    }

    GroupSheet(
        title = R.string.group_new,
        onDismiss = onDismiss,
        bottomBar = {
            GroupSheetButton(
                text = stringResource(R.string.group_create_action),
                isEnabled = name.isNotBlank() && !isCreating,
                onClick = ::create
            )
        }
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AboutHorizontalPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                // The group's own avatar, taking shape as it gets a name and members.
                GroupAvatar(
                    name = name,
                    color = MaterialTheme.colorScheme.primary,
                    members = selected.mapNotNull { fingerprint ->
                        candidates?.firstOrNull { it.fingerprint == fingerprint }?.let {
                            AvatarMember(it.nickname, groupMemberColor(fingerprint, palette))
                        }
                    } + AvatarMember(nickname, palette.accentOrange),
                    size = 88.dp,
                    modifier = Modifier.clearAndSetSemantics { }
                )
                GroupNameField(
                    name = name,
                    problem = problem,
                    onNameChange = {
                        name = it
                        problem = null
                    },
                    onDone = ::create
                )
                SecondaryText(
                    stringResource(R.string.group_create_explanation),
                    textAlign = TextAlign.Center
                )
            }
        }
        item {
            GroupHeading(
                if (selected.isEmpty()) R.string.group_add_members_optional
                else R.string.group_add_members,
                count = selected.size
            )
            CandidateList(
                candidates = candidates,
                selected = selected,
                emptyText = R.string.group_no_candidates_create,
                onToggle = { selected = selected.toggled(it) }
            )
        }
    }
}

@Composable
private fun GroupNameField(
    name: String,
    problem: String?,
    onNameChange: (String) -> Unit,
    onDone: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    TextField(
        value = name,
        onValueChange = onNameChange,
        modifier = Modifier.fillMaxWidth(),
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
        placeholder = { BodyText(stringResource(R.string.group_name_hint)) },
        singleLine = true,
        isError = problem != null,
        supportingText = problem?.let { { BodyText(it) } },
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Sentences,
            imeAction = ImeAction.Done
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        shape = RoundedCornerShape(16.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = colorScheme.surfaceVariant,
            unfocusedContainerColor = colorScheme.surfaceVariant,
            errorContainerColor = colorScheme.surfaceVariant,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            errorIndicatorColor = Color.Transparent
        )
    )
}

/** The one action a group sheet leads up to, always in reach below its list. */
@Composable
private fun GroupSheetButton(text: String, isEnabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = isEnabled,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AboutHorizontalPadding, vertical = 12.dp)
            .defaultMinSize(minHeight = 52.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold
        )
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
    GroupSheet(
        title = R.string.group_add_members,
        onDismiss = onDismiss,
        bottomBar = {
            GroupSheetButton(
                text = stringResource(R.string.group_add_selected),
                isEnabled = selected.isNotEmpty(),
                onClick = { onAdd(selected.toList()) }
            )
        }
    ) {
        item {
            CandidateList(
                candidates = candidates,
                selected = selected,
                emptyText = R.string.group_no_candidates,
                onToggle = { selected = selected.toggled(it) }
            )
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
        fingerprint = member.fingerprint,
        avatarColor = LocalBitchatPalette.current.accentOrange.takeIf { isSelf },
        avatarName = member.nickname,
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
                fingerprint = candidate.fingerprint,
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
                SelectionMark(isSelected)
            }
        }
    }
}

@Composable
private fun PersonRow(
    fingerprint: String,
    name: String,
    details: String,
    modifier: Modifier = Modifier,
    avatarName: String = name,
    avatarColor: Color? = null,
    trailing: @Composable () -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .padding(horizontal = SheetRowHorizontal, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PeerAvatar(
            name = avatarName,
            color = avatarColor ?: groupMemberColor(fingerprint, LocalBitchatPalette.current),
            modifier = Modifier.clearAndSetSemantics { }
        )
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

/** A round check mark, filled when [isSelected]. The row it sits in is the actual control. */
@Composable
private fun SelectionMark(isSelected: Boolean) {
    val colorScheme = MaterialTheme.colorScheme
    val fill by animateColorAsState(
        targetValue = if (isSelected) colorScheme.primary else Color.Transparent,
        animationSpec = tween(BitchatMotion.QUICK_MS),
        label = "selectionMark"
    )
    Box(
        modifier = Modifier
            .size(24.dp)
            .background(fill, CircleShape)
            .border(
                width = 1.5.dp,
                color = if (isSelected) colorScheme.primary
                else LocalBitchatPalette.current.textTertiary,
                shape = CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        if (isSelected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = colorScheme.onPrimary
            )
        }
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
            modifier = Modifier.size(width = PersonAvatarSize, height = SheetRowLeadingSlot)
        )
        Spacer(modifier = Modifier.width(12.dp))
        BodyText(stringResource(label), color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun ConfirmationDialog(
    title: String,
    text: String,
    @StringRes confirm: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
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
internal fun GroupSheet(
    @StringRes title: Int,
    onDismiss: () -> Unit,
    /** Stays below the list, above the keyboard. */
    bottomBar: (@Composable () -> Unit)? = null,
    content: LazyListScope.() -> Unit
) {
    BitchatBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxSize().imePadding()) {
            BitchatSheetTopBar(
                title = { BitchatSheetTitle(text = stringResource(title)) },
                onClose = onDismiss
            )
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
                content = content
            )
            bottomBar?.invoke()
        }
    }
}

@Composable
internal fun GroupHeading(@StringRes title: Int, count: Int = 0) {
    Text(
        text = stringResource(title) + if (count > 0) " ($count)" else "",
        fontFamily = BitchatFontFamily,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(bottom = 10.dp)
            .semantics { heading() }
    )
}

@Composable
internal fun GroupCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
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
internal fun BodyText(
    text: String,
    color: Color = Color.Unspecified
) {
    Text(text = text, fontFamily = BitchatFontFamily, fontSize = 14.sp, color = color)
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

private fun Set<String>.toggled(item: String): Set<String> =
    if (item in this) this - item else this + item

private const val ROUTE_REFRESH_MS = 2_000L
