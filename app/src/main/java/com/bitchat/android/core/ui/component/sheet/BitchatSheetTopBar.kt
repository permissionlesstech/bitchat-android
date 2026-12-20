package com.bitchat.android.core.ui.component.sheet

import androidx.compose.foundation.layout.RowScope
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
import com.bitchat.android.core.ui.component.button.CloseButton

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
        navigationIcon = { navigationIcon?.invoke() },
        actions = {
            actions()
            val dismiss = LocalSheetDismiss.current
            CloseButton(
                onClick = { dismiss?.invoke() ?: onClose() },
                // 2.dp from any preceding action, matching the conversation header's action spacing.
                modifier = Modifier.padding(start = 2.dp, end = 16.dp)
            )
        },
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
        navigationIcon = { navigationIcon?.invoke() },
        actions = {
            actions()
            val dismiss = LocalSheetDismiss.current
            CloseButton(
                onClick = { dismiss?.invoke() ?: onClose() },
                // 2.dp from any preceding action, matching the conversation header's action spacing.
                modifier = Modifier.padding(start = 2.dp, end = 16.dp)
            )
        },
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
