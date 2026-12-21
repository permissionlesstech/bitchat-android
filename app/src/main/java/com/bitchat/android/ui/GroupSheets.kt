package com.bitchat.android.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.PersonAddAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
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
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import kotlinx.coroutines.delay

/** Leading glyph tile size shared by group and member rows. */
private val GroupGlyphSize = 36.dp

/** Divider inset so rules start under the row text, past the leading glyph. */
private val GroupRowDividerInset = PaperSpacing.Card + GroupGlyphSize + 14.dp

/** Divider inset for rows led by a [PeerAvatar]. */
private val GroupPersonDividerInset = PaperSpacing.Card + 44.dp + 12.dp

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
    PeerSheetSection(title = stringResource(R.string.groups), modifier = modifier) {
        PaperCard(modifier = Modifier.fillMaxWidth()) {
            groups.forEach { group ->
                GroupRow(
                    group = group,
                    isCreator = group.creatorFingerprint.equals(myFingerprint, ignoreCase = true),
                    hasUnread = group.peerID in unreadConversationIDs,
                    onClick = { onGroupClick(group.peerID) }
                )
                PaperDivider(startInset = GroupRowDividerInset)
            }
            AddRow(R.string.group_new, onClick = onNewGroup)
        }
    }
}

@Composable
private fun GroupRow(
    group: BitchatGroup,
    isCreator: Boolean,
    hasUnread: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalPaperPalette.current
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
            .heightIn(min = 60.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = PaperSpacing.Card, vertical = 10.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = accessibilityDescription
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        GroupGlyph(hasUnread = hasUnread)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = group.name,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = if (hasUnread) FontWeight.SemiBold else FontWeight.Medium
                ),
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            MonoLabel(
                text = if (isCreator) "$creatorLabel · $memberCountLabel" else memberCountLabel
            )
        }
    }
}

/**
 * The `#` tile that stands for a group. An unread group gets an orange dot on its corner, the
 * same colour as every other "something is waiting for you" mark.
 */
@Composable
private fun GroupGlyph(hasUnread: Boolean, size: androidx.compose.ui.unit.Dp = GroupGlyphSize) {
    val palette = LocalPaperPalette.current
    Box(modifier = Modifier.size(size)) {
        Box(
            modifier = Modifier
                .size(size)
                .background(palette.sunken, RoundedCornerShape(size * 0.3f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "#",
                fontFamily = BitchatFontFamily,
                style = if (size > GroupGlyphSize) PaperType.title else MaterialTheme.typography.titleMedium,
                color = palette.inkMuted
            )
        }
        if (hasUnread) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(12.dp)
                    .background(palette.card, CircleShape)
                    .padding(2.dp)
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
    val palette = LocalPaperPalette.current

    GroupSheet(title = R.string.group_new, onDismiss = onDismiss) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        problem = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.group_name_label)) },
                    placeholder = { Text(stringResource(R.string.group_name_hint)) },
                    singleLine = true,
                    isError = problem != null,
                    supportingText = problem?.let { message ->
                        { Text(message, color = palette.accentRed) }
                    },
                    textStyle = MaterialTheme.typography.bodyLarge,
                    colors = paperTextFieldColors(),
                    shape = PaperShapes.CardSmall
                )
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_spec_lock),
                        contentDescription = null,
                        tint = palette.inkFaint,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(16.dp)
                    )
                    SecondaryText(stringResource(R.string.group_create_explanation))
                }
            }
        }
        item {
            PaperSectionHeader(stringResource(R.string.group_add_members_optional))
            CandidateList(
                candidates = candidates,
                selected = selected,
                emptyText = R.string.group_no_candidates_create,
                onToggle = { selected = selected.toggled(it) }
            )
        }
        item {
            PaperButton(
                text = stringResource(R.string.group_create),
                onClick = {
                    isCreating = true
                    viewModel.createGroup(name, selected.toList()) { result ->
                        isCreating = false
                        if (result.success) onDismiss() else problem = result.message
                    }
                },
                enabled = name.isNotBlank() && !isCreating,
                modifier = Modifier.fillMaxWidth()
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
    val palette = LocalPaperPalette.current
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
        // Identity of the group: a large # tile, its name, and a whispered member count.
        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GroupGlyph(hasUnread = false, size = 64.dp)
                Text(
                    text = "#${group.name}",
                    style = PaperType.title,
                    color = palette.ink,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                MonoLabel(
                    text = stringResource(
                        R.string.group_members_summary,
                        group.members.size,
                        BitchatGroup.MAX_MEMBERS
                    )
                )
                problem?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.accentRed,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
        item {
            PaperSectionHeader(stringResource(R.string.group_members))
            PaperCard(modifier = Modifier.fillMaxWidth()) {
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
                        onSetAdmin = { isAdmin ->
                            change { setAdmin(group.peerID, member.fingerprint, isAdmin) }
                        },
                        onRemove = { removing = member }
                    )
                }
                if (canManage && group.members.size < BitchatGroup.MAX_MEMBERS) {
                    PaperDivider(startInset = GroupRowDividerInset)
                    AddRow(R.string.group_add_members, icon = Icons.Outlined.PersonAddAlt) {
                        isAdding = true
                    }
                }
            }
        }
        item {
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                PaperRow(
                    title = stringResource(R.string.group_leave),
                    titleColor = palette.accentRed,
                    enabled = !isBusy,
                    leading = {
                        PaperRowIcon(
                            icon = Icons.AutoMirrored.Outlined.Logout,
                            tint = palette.accentRed,
                            container = palette.accentRed.copy(alpha = 0.12f)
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
            PaperButton(
                text = stringResource(R.string.group_add_selected),
                onClick = { onAdd(selected.toList()) },
                enabled = selected.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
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
    PersonRow(
        name = if (isSelf) stringResource(R.string.group_you, member.nickname) else member.nickname,
        avatarName = member.nickname,
        details = details.joinToString(" · "),
        detailDot = routeColor,
        isSelf = isSelf
    ) {
        if (!canManage) return@PersonRow
        Box {
            PaperIconButton(
                icon = Icons.Filled.MoreVert,
                contentDescription = stringResource(
                    R.string.cd_group_member_actions, member.nickname
                ),
                onClick = { isMenuOpen = true },
                elevated = false,
                container = Color.Transparent,
                tint = palette.inkMuted
            )
            PaperDropdownMenu(expanded = isMenuOpen, onDismissRequest = { isMenuOpen = false }) {
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (isAdmin) R.string.group_demote else R.string.group_make_admin
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.ink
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
                            stringResource(R.string.group_remove),
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.accentRed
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
    val palette = LocalPaperPalette.current
    if (candidates == null) {
        PaperCard(modifier = Modifier.fillMaxWidth()) {
            Box(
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
        }
        return
    }
    if (candidates.isEmpty()) {
        PaperCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.padding(PaperSpacing.Card),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PaperRowIcon(icon = Icons.Outlined.PersonAddAlt, tint = palette.inkMuted)
                SecondaryText(stringResource(emptyText), modifier = Modifier.weight(1f))
            }
        }
        return
    }
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        candidates.forEachIndexed { index, candidate ->
            if (index > 0) PaperDivider(startInset = GroupPersonDividerInset)
            val isSelected = candidate.fingerprint in selected
            PersonRow(
                name = candidate.nickname,
                details = stringResource(
                    if (candidate.isOnMesh) R.string.group_route_mesh else R.string.group_route_nostr
                ),
                detailDot = if (candidate.isOnMesh) palette.accentGreen else palette.accentPurple,
                modifier = Modifier.toggleable(
                    value = isSelected,
                    role = Role.Checkbox,
                    onValueChange = { onToggle(candidate.fingerprint) }
                )
            ) {
                PaperCheckMark(checked = isSelected)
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
            .then(
                if (checked) {
                    Modifier.background(palette.action, CircleShape)
                } else {
                    Modifier.border(1.5.dp, palette.inkFaint.copy(alpha = 0.6f), CircleShape)
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (checked) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = palette.onAction,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/**
 * A person in a group list. Group members are known by fingerprint rather than by a mesh or Nostr
 * identity, so the avatar stays neutral instead of borrowing a hue that would not match chat.
 */
@Composable
private fun PersonRow(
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
            color = if (isSelf) palette.accentOrange else palette.inkMuted
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (details.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (detailDot != null) PaperDot(color = detailDot, size = 6.dp)
                    MonoLabel(text = details)
                }
            }
        }
        trailing()
    }
}

@Composable
private fun AddRow(
    @StringRes label: Int,
    icon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Filled.Add,
    onClick: () -> Unit
) {
    PaperRow(
        title = stringResource(label),
        leading = { PaperRowIcon(icon = icon) },
        onClick = onClick
    )
}

@Composable
internal fun ConfirmationDialog(
    title: String,
    text: String,
    @StringRes confirm: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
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
            style = PaperButtonStyle.Destructive
        ),
        dismiss = PaperDialogAction(
            text = stringResource(android.R.string.cancel),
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
                contentPadding = PaddingValues(
                    start = PaperSpacing.Screen,
                    end = PaperSpacing.Screen,
                    top = 8.dp,
                    bottom = 32.dp
                ),
                verticalArrangement = Arrangement.spacedBy(PaperSpacing.Group),
                content = content
            )
        }
    }
}

@Composable
internal fun SecondaryText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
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
