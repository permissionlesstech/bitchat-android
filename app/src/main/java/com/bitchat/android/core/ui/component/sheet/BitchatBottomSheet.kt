package com.bitchat.android.core.ui.component.sheet

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.ui.theme.LocalPaperPalette
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Dismisses the enclosing [BitchatBottomSheet], playing the slide-down first.
 *
 * `ModalBottomSheet` only animates itself out when *it* initiates the dismissal — a swipe or a tap
 * on the scrim. Anything that closes a sheet programmatically (a close button, picking an item from
 * a list) previously flipped the caller's `isPresented` flag straight to false, which yanks the
 * composable out of the tree and makes the sheet vanish instantly.
 *
 * Anything inside a sheet that wants to close it should prefer this over calling its own
 * `onDismiss` directly.
 */
val LocalSheetDismiss = staticCompositionLocalOf<(() -> Unit)?> { null }

/** How a destination is presented, which decides how its header offers the way out. */
enum class Presentation {
    /** Slides up over what is beneath it: a close (X) at the end of its header. */
    Sheet,

    /** Pushed full screen and slid in from the side: a back arrow at the start of its header. */
    Page,
}

/**
 * The presentation of the nearest enclosing container. [BitchatBottomSheet] provides
 * [Presentation.Sheet] and the full-screen page container provides [Presentation.Page], so a
 * sheet opened from inside a page still gets its close button.
 */
val LocalPresentation = staticCompositionLocalOf { Presentation.Sheet }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BitchatBottomSheet(
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    /**
     * Insets the sheet keeps its content clear of. A sheet whose list scrolls under the
     * navigation bar passes none and pads the list itself.
     */
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.windowInsets },
    onDismissRequest: () -> Unit,
    /** Set to false to close it from the outside: it slides down, then calls [onDismissRequest]. */
    isOpen: Boolean = true,
    content: @Composable (ColumnScope.() -> Unit),
) {
    val scope = rememberCoroutineScope()

    // Runs the hide animation to completion, then tells the caller to drop the sheet. `hide()`
    // throws if the sheet is already on its way out (two rapid taps on a close button), which is
    // benign — the dismissal still has to go through.
    val animatedDismiss: () -> Unit = remember(sheetState, onDismissRequest) {
        {
            scope.launch {
                runCatching { sheetState.hide() }
                onDismissRequest()
            }
        }
    }

    LaunchedEffect(isOpen) { if (!isOpen) animatedDismiss() }

    val palette = LocalPaperPalette.current
    // Soft Paper: the sheet is a fresh sheet of the same paper, laid over a warm ink scrim, with a
    // short hairline grip so it reads as something you can pull down.
    ModalBottomSheet(
        modifier = modifier.windowInsetsPadding(WindowInsets.pageTop),
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        dragHandle = { PaperSheetGrip() },
        shape = PaperShapes.Sheet,
        containerColor = palette.paper,
        contentColor = palette.ink,
        scrimColor = palette.shadow.copy(alpha = if (palette.isDark) 0.6f else 0.32f),
        tonalElevation = 0.dp,
        contentWindowInsets = contentWindowInsets,
    ) {
        CompositionLocalProvider(
            LocalSheetDismiss provides animatedDismiss,
            LocalPresentation provides Presentation.Sheet,
        ) {
            content()
        }
    }
}

/** The grip at the top of every sheet. */
@Composable
fun PaperSheetGrip(modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    Box(modifier = modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(width = 36.dp, height = 4.dp)
                .background(if (palette.isDark) palette.hairline else palette.inkFaint.copy(alpha = 0.35f), RoundedCornerShape(2.dp))
        )
    }
}
