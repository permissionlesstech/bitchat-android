package com.bitchat.android.core.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.rememberTopBarAlpha

/**
 * The bar and the list of a page or sheet about one thing. The list runs on behind the navigation
 * bar, unless [bottomBar] stays below it.
 */
@Composable
internal fun TitledList(
    @StringRes title: Int,
    onDismiss: () -> Unit,
    bottomBar: (@Composable () -> Unit)? = null,
    /** Zero for items that bring their own margin. */
    horizontalPadding: Dp = PaperSpacing.Screen,
    itemSpacing: Dp = PaperSpacing.Group,
    content: LazyListScope.() -> Unit
) {
    val listState = rememberLazyListState()
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        BitchatSheetTopBar(
            title = { BitchatSheetTitle(text = stringResource(title)) },
            onClose = onDismiss,
            backgroundAlpha = rememberTopBarAlpha(listState),
            modifier = Modifier.zIndex(1f)
        )
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(
                start = horizontalPadding,
                end = horizontalPadding,
                top = 8.dp,
                bottom = 32.dp + if (bottomBar == null) navigationBar else 0.dp
            ),
            verticalArrangement = Arrangement.spacedBy(itemSpacing),
            content = content
        )
        if (bottomBar != null) {
            Box(Modifier.windowInsetsPadding(WindowInsets.navigationBars)) { bottomBar() }
        }
    }
}
