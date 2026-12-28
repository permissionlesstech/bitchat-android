package com.bitchat.android.ui.miniapps

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealEach
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.miniapps.LibraryApp
import com.bitchat.android.miniapps.MiniApps
import com.bitchat.android.model.MiniAppInvite
import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.ChatViewModel
import com.bitchat.android.ui.SecondaryText
import com.bitchat.android.ui.TitledColumn
import com.bitchat.android.ui.rememberConversationPerson
import com.bitchat.android.ui.rememberTopBarAlpha
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The apps we have. A tap invites the chat to one and opens it. */
@Composable
internal fun MiniAppsScreen(
    conversationID: String,
    viewModel: ChatViewModel,
    onDismiss: () -> Unit,
    onLeft: () -> Unit,
    /** Opens the app of an invite that we have just sent. */
    onOpen: (invite: String) -> Unit
) {
    val currentOnLeft by rememberUpdatedState(onLeft)
    DisposableEffect(conversationID) { onDispose { currentOnLeft() } }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apps by viewModel.miniApps.apps.collectAsStateWithLifecycle()
    val appConversation = miniAppConversationOf(conversationID, rememberConversationPerson(conversationID, viewModel))
    var isSharing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<LibraryApp?>(null) }
    var problem by remember { mutableStateOf<MiniApps.AddResult?>(null) }

    fun share(app: LibraryApp) {
        if (isSharing || appConversation == null) return
        isSharing = true
        scope.launch {
            val invite = viewModel.miniApps.share(appConversation, app.hashHex)?.encode()
            if (invite == null) {
                isSharing = false
                return@launch
            }
            viewModel.sendPrivateChatSheetMessage(conversationID, invite) { isAccepted ->
                isSharing = false
                // If not, the chat says why.
                if (isAccepted) onOpen(invite) else onDismiss()
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val file = withContext(Dispatchers.IO) { readHtmlFile(context, uri) }
            problem = file?.let { viewModel.miniApps.add(it.second, it.first) } ?: MiniApps.AddResult.NOT_AN_APP
        }
    }

    removing?.let { app ->
        RemoveAppDialog(app, onDismiss = { removing = null }, onConfirm = { viewModel.miniApps.remove(app.hashHex) })
    }

    BitchatScreenContainer(extendsBehindNavigationBar = true) {
        val listState = rememberLazyListState()
        val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        TitledColumn(
            title = R.string.mini_apps_title,
            onDismiss = onDismiss,
            barAlpha = rememberTopBarAlpha { listState.canScrollBackward }
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(top = 4.dp, bottom = 32.dp + navigationBar)
            ) {
                item(key = "explanation") {
                    SecondaryText(
                        text = stringResource(R.string.mini_apps_explanation),
                        modifier = Modifier.padding(horizontal = PaperSpacing.Screen).padding(bottom = 14.dp)
                    )
                }
                item(key = "shipped") {
                    AppGroup(apps.filter { it.isBuiltIn }, onOpen = ::share, onRemove = null)
                }
                item(key = "added") {
                    PaperReveal(visible = apps.any { !it.isBuiltIn }) {
                        PaperSectionHeader(
                            text = stringResource(R.string.mini_apps_added),
                            modifier = Modifier.padding(horizontal = PaperSpacing.Screen).padding(top = 14.dp)
                        )
                    }
                    AppGroup(
                        apps.filterNot { it.isBuiltIn },
                        onOpen = ::share,
                        onRemove = { removing = it }
                    )
                    Spacer(Modifier.height(18.dp))
                }
                item(key = "add") {
                    val note = when (problem) {
                        MiniApps.AddResult.NOT_AN_APP -> R.string.mini_app_not_an_app
                        MiniApps.AddResult.NO_SPACE -> R.string.mini_app_no_space
                        else -> R.string.mini_app_add_hint
                    }
                    PaperGroup {
                        PaperRow(
                            title = stringResource(R.string.mini_app_add),
                            subtitle = stringResource(note),
                            subtitleMaxLines = 4,
                            subtitleColor = if (note == R.string.mini_app_add_hint) LocalPaperPalette.current.inkMuted
                            else LocalPaperPalette.current.accentRed,
                            leading = { PaperRowIcon(PaperIcons.Plus) },
                            onClick = {
                                problem = null
                                runCatching { picker.launch(arrayOf("text/html", "application/xhtml+xml")) }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoveAppDialog(app: LibraryApp, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    PaperAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.mini_app_remove),
        text = app.manifest.name,
        confirm = PaperDialogAction(
            text = stringResource(R.string.mini_app_remove),
            style = PaperButtonStyle.Destructive,
            onClick = {
                onDismiss()
                onConfirm()
            }
        ),
        dismiss = PaperDialogAction(text = stringResource(R.string.cancel), onClick = onDismiss)
    )
}

@Composable
private fun AppGroup(apps: List<LibraryApp>, onOpen: (LibraryApp) -> Unit, onRemove: ((LibraryApp) -> Unit)?) {
    PaperReveal(apps.takeIf { it.isNotEmpty() }) { shown ->
        PaperGroup {
            PaperRevealEach(shown, itemKey = { it.hashHex }, container = { rows -> Column { rows() } }) { app ->
                Column {
                    if (app != shown.first()) PaperDivider(startInset = AppRowInset)
                    AppRow(app, onOpen = { onOpen(app) }, onRemove = onRemove?.let { { it(app) } })
                }
            }
        }
    }
}

/** The apps that come with BitChat have their names and descriptions in every language. */
@Composable
internal fun LibraryApp.shownName(): String = when (shippedAs) {
    "chess.html" -> stringResource(R.string.mini_app_chess)
    "four-in-a-row.html" -> stringResource(R.string.mini_app_four_in_a_row)
    "sea-battle.html" -> stringResource(R.string.mini_app_sea_battle)
    "doodle-wall.html" -> stringResource(R.string.mini_app_doodle_wall)
    else -> manifest.name
}

@Composable
private fun LibraryApp.shownDescription(): String = when (shippedAs) {
    "chess.html" -> stringResource(R.string.mini_app_chess_about)
    "four-in-a-row.html" -> stringResource(R.string.mini_app_four_in_a_row_about)
    "sea-battle.html" -> stringResource(R.string.mini_app_sea_battle_about)
    "doodle-wall.html" -> stringResource(R.string.mini_app_doodle_wall_about)
    else -> manifest.description
}

@Composable
private fun AppRow(app: LibraryApp, onOpen: () -> Unit, onRemove: (() -> Unit)?) {
    var isMenuOpen by remember { mutableStateOf(false) }
    PaperRow(
        title = app.shownName(),
        subtitle = app.shownDescription().ifEmpty { null },
        leading = { MiniAppIcon(app.manifest.icon, size = AppRowIcon) },
        trailing = onRemove?.let { remove ->
            {
                Box {
                    PaperIconButton(
                        icon = PaperIcons.Ellipsis,
                        contentDescription = stringResource(R.string.cd_app_options),
                        onClick = { isMenuOpen = true }
                    )
                    PaperDropdownMenu(
                        expanded = isMenuOpen,
                        onDismissRequest = { isMenuOpen = false },
                        actions = listOf(
                            PaperMenuAction(
                                title = stringResource(R.string.mini_app_remove),
                                icon = PaperIcons.Trash,
                                isDestructive = true,
                                onClick = remove
                            )
                        )
                    )
                }
            }
        },
        onClick = onOpen
    )
}

private val AppRowIcon = 40.dp
private val AppRowInset = PaperSpacing.Card + AppRowIcon + 14.dp

/** The name and content of a picked file, or null if it cannot be read or is too large for an app. */
private fun readHtmlFile(context: Context, uri: Uri): Pair<String, ByteArray>? = runCatching {
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
        .orEmpty().substringBeforeLast('.')
    val content = context.contentResolver.openInputStream(uri)?.use { input ->
        val buffer = ByteArray(MiniAppInvite.MAX_SIZE_BYTES + 1)
        var size = 0
        while (size < buffer.size) {
            val read = input.read(buffer, size, buffer.size - size)
            if (read < 0) break
            size += read
        }
        buffer.copyOf(size)
    } ?: return null
    name to content
}.getOrNull()
