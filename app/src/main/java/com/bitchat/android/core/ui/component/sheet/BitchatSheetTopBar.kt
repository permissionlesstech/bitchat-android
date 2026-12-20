package com.bitchat.android.core.ui.component.sheet

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.button.CloseButton

/**
 * The way out of a top bar. A sheet keeps its close (X) at the end; a full-screen page instead
 * gets a back arrow at the start, unless the caller already put its own navigation there (a
 * sub-view's back to its parent), in which case that one is the way out.
 */
@Composable
private fun SheetTopBarNavigation(
    onClose: () -> Unit,
    navigationIcon: (@Composable () -> Unit)?,
) {
    when {
        navigationIcon != null -> navigationIcon()
        LocalPresentation.current == Presentation.Page -> BackButton(
            onClick = onClose,
            // Lands on the same 20.dp screen margin the close button keeps at the other edge.
            modifier = Modifier.padding(start = 16.dp, end = 4.dp)
        )
    }
}

@Composable
private fun RowScope.SheetTopBarActions(
    onClose: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    actions()
    if (LocalPresentation.current == Presentation.Page) {
        // Keep trailing actions on the screen margin now that no close button sits after them.
        Spacer(Modifier.width(14.dp))
        return
    }
    val dismiss = LocalSheetDismiss.current
    CloseButton(
        onClick = { dismiss?.invoke() ?: onClose() },
        // 2.dp from any preceding action, matching the conversation header's action spacing.
        modifier = Modifier.padding(start = 2.dp, end = 16.dp)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BitchatSheetTopBar(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    backgroundAlpha: Float = 0.98f,
    title: @Composable () -> Unit,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    TopAppBar(
        title = title,
        navigationIcon = { SheetTopBarNavigation(onClose, navigationIcon) },
        actions = { SheetTopBarActions(onClose, actions) },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = LocalBitchatPalette.current.paper.copy(alpha = backgroundAlpha),
            scrolledContainerColor = LocalBitchatPalette.current.paper.copy(alpha = backgroundAlpha),
            titleContentColor = LocalBitchatPalette.current.ink,
            navigationIconContentColor = LocalBitchatPalette.current.ink,
            actionIconContentColor = LocalBitchatPalette.current.ink
        ),
        modifier = modifier
    )
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BitchatSheetCenterTopBar(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    backgroundAlpha: Float = 0.98f,
    title: @Composable () -> Unit,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    CenterAlignedTopAppBar(
        title = title,
        navigationIcon = { SheetTopBarNavigation(onClose, navigationIcon) },
        actions = { SheetTopBarActions(onClose, actions) },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = LocalBitchatPalette.current.paper.copy(alpha = backgroundAlpha),
            scrolledContainerColor = LocalBitchatPalette.current.paper.copy(alpha = backgroundAlpha),
            titleContentColor = LocalBitchatPalette.current.ink,
            navigationIconContentColor = LocalBitchatPalette.current.ink,
            actionIconContentColor = LocalBitchatPalette.current.ink
        ),
        modifier = modifier
    )
}

/**
 * Sheet title: sans, semibold, with an optional mono caption underneath (`4 PEERS · ENCRYPTED`).
 */
@Composable
fun BitchatSheetTitle(text: String, subtitle: String? = null) {
    androidx.compose.foundation.layout.Column {
        Text(
            text = text,
            style = PaperType.title,
            color = LocalBitchatPalette.current.ink,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            MonoLabel(text = subtitle)
        }
    }
}
