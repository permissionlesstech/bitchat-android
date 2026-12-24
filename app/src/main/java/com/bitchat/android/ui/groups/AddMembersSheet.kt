package com.bitchat.android.ui.groups

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.chat.NearbyOffCard

@Composable
internal fun AddMembersSheet(
    group: BitchatGroup,
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    onAdd: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    var selected by rememberSaveable(stateSaver = StringSetSaver) { mutableStateOf(emptySet<String>()) }
    var isDone by remember { mutableStateOf(false) }
    val candidates = inviteCandidates(viewModel)?.filterNot { group.isMember(it.fingerprint) }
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
            GroupCandidateList(
                candidates = candidates,
                selected = selected,
                emptyText = R.string.group_no_candidates,
                onToggle = { selected = selected.toggled(it) }
            )
        }
    }
}
