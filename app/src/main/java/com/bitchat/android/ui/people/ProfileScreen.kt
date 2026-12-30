package com.bitchat.android.ui.people

import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.groups.rememberTopBarAlpha
import com.bitchat.android.ui.settings.RowChevron
import com.bitchat.android.ui.verification.QrCard
import com.bitchat.android.ui.verification.rememberMyQrString
import androidx.compose.ui.zIndex
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.platform.LocalContext
import com.bitchat.android.ui.placefeed.findActivity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperTextFieldColors
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.ui.theme.LocalPaperPalette

/** You: the name others see, the code that lets them verify you, and the way to the settings. */
@Composable
fun ProfileScreen(
    viewModel: ChatViewModel,
    onDismiss: () -> Unit,
    onScan: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onInviteFriends: () -> Unit = {}
) {
    val palette = LocalPaperPalette.current
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val qrString = rememberMyQrString(viewModel, nickname)

    BitchatScreenContainer(modifier = modifier, extendsBehindNavigationBar = true) {
        val scrollState = rememberScrollState()
        Column(modifier = Modifier.fillMaxSize().imePadding()) {
            BitchatSheetTopBar(
                onClose = onDismiss,
                title = { BitchatSheetTitle(text = stringResource(R.string.profile_title)) },
                backgroundAlpha = rememberTopBarAlpha { scrollState.value > 0 },
                modifier = Modifier.zIndex(1f)
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = PaperSpacing.Screen)
                    .padding(
                        top = 12.dp,
                        bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    ),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                OwnAvatar(name = nickname, size = 72.dp)
                Spacer(Modifier.height(16.dp))
                NicknameField(nickname = nickname, onSave = viewModel::setNickname)

                PaperReveal(qrString.ifBlank { null }) { data ->
                    QrCard(data = data, nickname = nickname, modifier = Modifier.padding(top = PaperSpacing.Group))
                }

                Spacer(Modifier.height(PaperSpacing.Group))
                PaperCard(modifier = Modifier.fillMaxWidth()) {
                    PaperRow(
                        title = stringResource(R.string.friend_invite_title),
                        leading = { PaperRowIcon(icon = PaperIcons.UserPlus) },
                        trailing = { RowChevron() },
                        onClick = onInviteFriends
                    )
                    PaperDivider(startInset = PaperRowIconInset)
                    PaperRow(
                        title = stringResource(R.string.verify_scan_someone),
                        leading = { PaperRowIcon(icon = PaperIcons.ScanQrCode) },
                        trailing = { RowChevron() },
                        onClick = onScan
                    )
                    PaperDivider(startInset = PaperRowIconInset)
                    PaperRow(
                        title = stringResource(R.string.about_tab_settings),
                        leading = { PaperRowIcon(icon = PaperIcons.Settings) },
                        trailing = { RowChevron() },
                        onClick = onOpenSettings
                    )
                }
            }
        }
    }
}

/**
 * Your name. It is announced to the mesh, so it is saved once, when you finish typing, and never
 * empty.
 */
@Composable
private fun NicknameField(nickname: String, onSave: (String) -> Unit) {
    val focusManager = LocalFocusManager.current
    var draft by rememberSaveable { mutableStateOf<String?>(null) }

    fun save() {
        val name = draft?.trim()
        draft = null
        if (!name.isNullOrEmpty() && name != nickname) onSave(name)
    }
    val currentSave by rememberUpdatedState(::save)
    val activity = LocalContext.current.findActivity()
    DisposableEffect(Unit) {
        onDispose {
            // A rotation or theme change is not the end of typing: the draft survives it.
            if (activity?.isChangingConfigurations != true) currentSave()
        }
    }

    val nameLabel = stringResource(R.string.nickname_hint)
    OutlinedTextField(
        value = draft ?: nickname,
        onValueChange = { draft = it },
        placeholder = { Text(nameLabel) },
        trailingIcon = {
            Icon(PaperIcons.Pencil, contentDescription = null, modifier = Modifier.size(18.dp))
        },
        singleLine = true,
        shape = PaperShapes.CardSmall,
        colors = paperTextFieldColors(),
        textStyle = MaterialTheme.typography.titleMedium,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            imeAction = ImeAction.Done
        ),
        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { if (!it.isFocused) save() }
            .semantics { contentDescription = nameLabel }
    )
}
