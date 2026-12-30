package com.bitchat.android.ui.miniapps

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperChip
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
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.miniapps.LibraryApp
import com.bitchat.android.miniapps.MiniAppShelf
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
    var chosenShelf by rememberSaveable { mutableStateOf<MiniAppShelf?>(null) }
    val shelves = remember(apps, conversationID) { shelvesFor(apps, isGroup = GroupIds.isGroup(conversationID)) }
    val columns = if (LocalDensity.current.fontScale > 1.3f) 1 else 2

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
                item(key = "shelves") {
                    ShelfChips(shelves.map { it.first }, chosenShelf, onChoose = { chosenShelf = it })
                }
                shelves.filter { (shelf, _) -> chosenShelf == null || chosenShelf == shelf }.forEach { (shelf, shown) ->
                    if (chosenShelf == null) item(key = shelf.name) {
                        PaperSectionHeader(
                            text = stringResource(shelf.title),
                            modifier = Modifier.animateItem().padding(horizontal = PaperSpacing.Screen).padding(top = 10.dp)
                        )
                    }
                    items(shown.chunked(columns), key = { it.first().hashHex }) { row ->
                        AppCards(row, columns, onOpen = ::share, modifier = Modifier.animateItem())
                    }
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
                    PaperGroup(Modifier.padding(horizontal = PaperSpacing.Screen)) {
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
        PaperGroup(Modifier.padding(horizontal = PaperSpacing.Screen)) {
            PaperRevealEach(shown, itemKey = { it.hashHex }, container = { rows -> Column { rows() } }) { app ->
                Column {
                    if (app != shown.first()) PaperDivider(startInset = AppRowInset)
                    AppRow(app, onOpen = { onOpen(app) }, onRemove = onRemove?.let { { it(app) } })
                }
            }
        }
    }
}

/** What there is to play or do here, with what fits this chat best first. */
internal fun shelvesFor(apps: List<LibraryApp>, isGroup: Boolean): List<Pair<MiniAppShelf, List<LibraryApp>>> {
    val order = if (isGroup) {
        listOf(MiniAppShelf.USEFUL, MiniAppShelf.FOR_GROUPS, MiniAppShelf.TOGETHER, MiniAppShelf.FOR_TWO, MiniAppShelf.ALONE)
    } else {
        listOf(MiniAppShelf.FOR_TWO, MiniAppShelf.TOGETHER, MiniAppShelf.USEFUL, MiniAppShelf.ALONE, MiniAppShelf.FOR_GROUPS)
    }
    return order.map { shelf -> shelf to apps.filter { it.shelf == shelf && (isGroup || it.manifest.minPlayers <= 2) } }
        .filter { it.second.isNotEmpty() }
}

private val MiniAppShelf.title: Int
    @StringRes get() = when (this) {
        MiniAppShelf.FOR_TWO -> R.string.mini_apps_for_two
        MiniAppShelf.FOR_GROUPS -> R.string.mini_apps_for_groups
        MiniAppShelf.USEFUL -> R.string.mini_apps_useful
        MiniAppShelf.TOGETHER -> R.string.mini_apps_together
        MiniAppShelf.ALONE -> R.string.mini_apps_alone
    }

@Composable
private fun ShelfChips(shelves: List<MiniAppShelf>, chosen: MiniAppShelf?, onChoose: (MiniAppShelf?) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .selectableGroup()
            // Room for the shadow of the chips.
            .padding(horizontal = PaperSpacing.Screen, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        PaperChip(stringResource(R.string.place_feed_filter_all), chosen == null, onClick = { onChoose(null) })
        shelves.forEach { shelf ->
            PaperChip(stringResource(shelf.title), chosen == shelf, onClick = { onChoose(shelf) })
        }
    }
}

/** Cards side by side, all as high as the highest. */
@Composable
private fun AppCards(apps: List<LibraryApp>, columns: Int, onOpen: (LibraryApp) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PaperSpacing.Screen, vertical = 5.dp)
            .height(IntrinsicSize.Max),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        apps.forEach { app ->
            PaperCard(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onClick = { onOpen(app) },
                contentPadding = PaddingValues(14.dp)
            ) {
                MiniAppIcon(app.manifest.icon, size = AppCardIcon)
                Text(
                    text = app.shownName(),
                    style = MaterialTheme.typography.titleMedium,
                    color = LocalPaperPalette.current.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 10.dp)
                )
                Text(
                    text = app.shownDescription(),
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalPaperPalette.current.inkMuted,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
        repeat(columns - apps.size) { Spacer(Modifier.weight(1f)) }
    }
}

/** The apps that come with BitChat have their names and descriptions in every language. */
@Composable
internal fun LibraryApp.shownName(): String = name(LocalConfiguration.current.locales[0].toLanguageTag())

@Composable
private fun LibraryApp.shownDescription(): String = description(LocalConfiguration.current.locales[0].toLanguageTag())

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

private val AppCardIcon = 48.dp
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
