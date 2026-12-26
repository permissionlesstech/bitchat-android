package com.bitchat.android.ui.reactions.emoji

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.SearchField
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import kotlinx.coroutines.launch

/**
 * Every emoji the device can draw, for reacting with any of them.
 *
 * Opens at half height and grows when scrolled or searched. Emoji in [reactedWith] are this
 * user's reactions already; picking one again takes it back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EmojiPickerSheet(
    reactedWith: Set<String>,
    onEmoji: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val scope = rememberCoroutineScope()
    BitchatBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // The grid scrolls under the navigation bar and keeps its last row clear of it itself.
        contentWindowInsets = { WindowInsets(0) },
    ) {
        val dismiss = LocalSheetDismiss.current ?: onDismiss
        EmojiPicker(
            reactedWith = reactedWith,
            onPick = { emoji ->
                onEmoji(emoji)
                dismiss()
            },
            onSearchFocused = { scope.launch { sheetState.expand() } },
            modifier = Modifier.fillMaxHeight(),
        )
    }
}

/** The picker without its sheet: search, category tabs, and the grid. */
@Composable
internal fun EmojiPicker(
    reactedWith: Set<String>,
    onPick: (String) -> Unit,
    onSearchFocused: () -> Unit,
    modifier: Modifier = Modifier,
    loadCatalog: suspend (android.content.Context) -> EmojiCatalog = EmojiCatalog::load,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val catalog by produceState<EmojiCatalog?>(null, context) { value = loadCatalog(context) }
    val history = remember(context) { EmojiPickerHistory.from(context) }
    var query by rememberSaveable { mutableStateOf("") }
    val tones = remember { SkinTonePopupState() }

    // Read once per opening, so the grid does not reshuffle under the finger.
    val content = remember(catalog) {
        catalog?.let { PickerContent.browse(it, history.recent(), history::preferredForm) }
    }
    val results = remember(catalog, query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) null else catalog?.let { PickerContent.results(it.search(trimmed), history::preferredForm) }
    }
    val isSearch = results != null
    // The results start at their top, and so does everything after a search.
    val gridState = remember(isSearch) { LazyGridState() }
    val page = remember(content, results, query, gridState) {
        (results ?: content)?.let { PickerPage(it, isSearch, query.trim(), gridState) }
    }

    val pick: (String) -> Unit = { emoji ->
        tones.close()
        history.recordUse(emoji, catalog?.choiceFor(emoji))
        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
        onPick(emoji)
    }


    Column(modifier.fillMaxWidth()) {
        // The sheet already draws its grip; leave a breath of paper under it.
        Spacer(Modifier.height(10.dp))
        SearchField(
            query = query,
            onQueryChange = {
                tones.close()
                query = it
            },
            placeholder = stringResource(R.string.emoji_search_hint),
            onFocused = onSearchFocused,
            modifier = Modifier.padding(horizontal = PaperSpacing.Screen).testTag(EMOJI_SEARCH_TAG),
        )
        PaperReveal(page?.takeIf { !it.isSearch }) {
            CategoryTabs(content = it.content, gridState = it.gridState, onSelect = tones::close)
        }
        EmojiGrid(
            page = page,
            reactedWith = reactedWith,
            tones = tones,
            onPick = pick,
            modifier = Modifier.weight(1f),
        )
    }
}

internal const val EMOJI_SEARCH_TAG = "emoji_picker_search"
