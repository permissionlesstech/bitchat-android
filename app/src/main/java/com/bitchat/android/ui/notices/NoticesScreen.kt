package com.bitchat.android.ui.notices

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.pageTop
import com.bitchat.android.core.ui.BitchatScreenContainer
import com.bitchat.android.core.ui.ConfirmationDialog
import com.bitchat.android.notices.Notice
import com.bitchat.android.notices.NoticeDraft
import com.bitchat.android.notices.NoticesState
import com.bitchat.android.ui.placefeed.PlaceFeedHorizontalPadding
import com.bitchat.android.ui.placefeed.copyToClipboard
import com.bitchat.android.ui.placefeed.rememberNowSeconds

/** The notices on the mesh board, and the field to write one. */
@Composable
fun NoticesScreen(viewModel: NoticesViewModel, onDismiss: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    // Whatever arrives while the page is open is seen as well.
    LifecycleResumeEffect(state.new) {
        viewModel.markSeen(state.new)
        onPauseOrDispose { }
    }
    BitchatScreenContainer(modifier = Modifier.fillMaxSize(), applySystemBarInsets = false) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.pageTop)) {
            NoticesPage(
                state = state,
                draft = viewModel.draft,
                error = error,
                onDismissError = viewModel::clearError,
                onPost = viewModel::post,
                onHide = viewModel::hide,
                onDelete = viewModel::delete,
                onBlock = viewModel::block,
                onClose = onDismiss,
                modifier = Modifier.windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NoticesPage(
    state: NoticesState,
    draft: NoticeDraft,
    @StringRes error: Int?,
    onDismissError: () -> Unit,
    onPost: () -> Unit,
    onHide: (Notice) -> Unit,
    onDelete: (Notice) -> Unit,
    onBlock: (Notice) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val nowSeconds = rememberNowSeconds()
    val listState = rememberLazyListState()
    var deleting by remember { mutableStateOf<Notice?>(null) }
    var blocking by remember { mutableStateOf<Notice?>(null) }
    val title = stringResource(R.string.notices_title)

    // A list at its top stays there. It would otherwise hold on to what was first before.
    DisposableEffect(state.notices.firstOrNull()?.id) {
        if (!listState.canScrollBackward) listState.requestScrollToItem(0)
        onDispose { }
    }
    // What we post comes into view, wherever the list was.
    var hasPosted by remember { mutableStateOf(false) }
    val newestOwn = state.notices.filter { it.isOwn }.maxByOrNull { it.post.createdAtMs }
    LaunchedEffect(newestOwn?.id) {
        if (!hasPosted || newestOwn == null) return@LaunchedEffect
        hasPosted = false
        listState.animateScrollToItem(state.notices.indexOf(newestOwn))
    }

    Column(modifier.fillMaxSize()) {
        BitchatSheetTopBar(onClose = onClose, title = { BitchatSheetTitle(title) })
        if (state.notices.isEmpty()) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.Center
            ) {
                PaperEmptyState(
                    icon = PaperIcons.Megaphone,
                    title = stringResource(R.string.notices_empty_title),
                    body = stringResource(R.string.notices_empty_body)
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = PlaceFeedHorizontalPadding,
                    end = PlaceFeedHorizontalPadding,
                    top = 8.dp,
                    bottom = 20.dp
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(state.notices, key = { it.id }) { notice ->
                    NoticeCard(
                        notice = notice,
                        actions = NoticeActions(
                            onCopy = { copyToClipboard(context, title, notice.post.content) },
                            onHide = { onHide(notice) },
                            onDelete = { deleting = notice },
                            onBlock = { blocking = notice }
                        ),
                        nowSeconds = nowSeconds,
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
        NoticeComposer(
            draft = draft,
            replacesOldest = state.isOwnLimitReached,
            error = error,
            onDismissError = onDismissError,
            onSend = {
                hasPosted = true
                onPost()
            }
        )
    }

    deleting?.let { notice ->
        ConfirmationDialog(
            title = stringResource(R.string.notices_delete_title),
            text = stringResource(R.string.notices_delete_text),
            confirm = R.string.place_feed_action_delete,
            onConfirm = { onDelete(notice) },
            onDismiss = { deleting = null }
        )
    }
    blocking?.let { notice ->
        ConfirmationDialog(
            title = stringResource(R.string.person_block_title, notice.authorName()),
            text = stringResource(R.string.person_block_text),
            confirm = R.string.person_block,
            onConfirm = { onBlock(notice) },
            onDismiss = { blocking = null }
        )
    }
}
