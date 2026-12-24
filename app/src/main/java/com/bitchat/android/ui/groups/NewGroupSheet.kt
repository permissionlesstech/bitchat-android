package com.bitchat.android.ui.groups

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperTextFieldColors
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.chat.NearbyOffCard
import com.bitchat.android.ui.people.AvatarMember
import com.bitchat.android.ui.people.GroupAvatar
import com.bitchat.android.ui.people.OverviewAvatarSize
import com.bitchat.android.ui.people.groupMemberColor
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

@Composable
internal fun NewGroupSheet(
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    onDismiss: () -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable(stateSaver = StringSetSaver) { mutableStateOf(emptySet<String>()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var isCreating by remember { mutableStateOf(false) }
    val candidates = inviteCandidates(viewModel)
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val palette = LocalPaperPalette.current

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
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        problem = null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = nameLabel },
                    placeholder = { Text(nameLabel) },
                    singleLine = true,
                    isError = problem != null,
                    supportingText = problem?.let { message ->
                        { Text(message, color = palette.accentRed) }
                    },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(onDone = { create() }),
                    textStyle = MaterialTheme.typography.bodyLarge,
                    colors = paperTextFieldColors(),
                    shape = PaperShapes.CardSmall
                )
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
            GroupCandidateList(
                candidates = candidates,
                selected = selected,
                emptyText = R.string.group_no_candidates_create,
                onToggle = { selected = selected.toggled(it) }
            )
        }
    }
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
