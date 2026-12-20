package com.bitchat.android.core.ui.component.sheet

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import com.bitchat.android.ui.theme.LocalBitchatPalette
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.Modifier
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

    ModalBottomSheet(
        modifier = modifier.statusBarsPadding(),
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        dragHandle = { SheetGrabber() },
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = LocalBitchatPalette.current.groupedBackground,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f),
        contentWindowInsets = contentWindowInsets,
    ) {
        CompositionLocalProvider(LocalSheetDismiss provides animatedDismiss) {
            content()
        }
    }
}

/** The small pill at the top of every sheet: shows it can be dragged away. */
@Composable
fun SheetGrabber(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = 36.dp, height = 5.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f))
        )
    }
}
