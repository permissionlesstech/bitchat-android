package com.bitchat.android.core.ui

import androidx.annotation.StringRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.rememberTopBarAlpha
import com.bitchat.android.ui.theme.BitchatMotion

/**
 * The bar and the list of a page or sheet about one thing. The list runs on behind the navigation
 * bar, unless [bottomBar] stays below it.
 */
@Composable
internal fun TitledList(
    @StringRes title: Int,
    onDismiss: () -> Unit,
    bottomBar: (@Composable () -> Unit)? = null,
    /** Zero for items that bring their own gaps. */
    itemSpacing: Dp = PaperSpacing.Group,
    content: LazyListScope.() -> Unit
) {
    val listState = rememberLazyListState()
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    TitledColumn(title, onDismiss, barAlpha = rememberTopBarAlpha(listState)) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(
                start = PaperSpacing.Screen,
                end = PaperSpacing.Screen,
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

/** The bar of a page or sheet about one thing, over the [content] that scrolls under it. */
@Composable
internal fun TitledColumn(
    @StringRes title: Int,
    onDismiss: () -> Unit,
    barAlpha: Float,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        BitchatSheetTopBar(
            title = { BitchatSheetTitle(text = stringResource(title)) },
            onClose = onDismiss,
            backgroundAlpha = barAlpha,
            modifier = Modifier.zIndex(1f)
        )
        content()
    }
}

/** [rememberTopBarAlpha] for what is no list. */
@Composable
internal fun rememberTopBarAlpha(isScrolled: () -> Boolean): Float {
    val isUnderBar by remember { derivedStateOf(isScrolled) }
    return animateFloatAsState(
        targetValue = if (isUnderBar) 1f else 0f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "topBarAlpha"
    ).value
}
