package com.bitchat.android.core.ui.component.sheet

import com.bitchat.android.ui.theme.BitchatMotion
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.ui.theme.LocalPaperPalette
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
            // TopAppBar adds 4.dp + 4.dp touch-target inset on the 40.dp disc -> 8.dp lands at 16.dp.
            modifier = Modifier.padding(start = 8.dp, end = 2.dp)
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
        // Keep trailing actions aligned with the 16.dp screen margin.
        Spacer(Modifier.width(8.dp))
        return
    }
    val dismiss = LocalSheetDismiss.current
    CloseButton(
        onClick = { dismiss?.invoke() ?: onClose() },
        // TopAppBar adds 4.dp + 4.dp touch-target inset on the 40.dp disc -> 8.dp lands at 16.dp.
        modifier = Modifier.padding(start = 2.dp, end = 8.dp)
    )
}

/**
 * Height of every page and sheet header, the chat's included, so the way back stays in one place
 * as you move between them.
 */
val PageHeaderHeight = 52.dp

/**
 * What every page keeps clear of at its top: the status bar, or the camera cutout on the phones
 * where that reaches lower. With only the status bar, a header would add the rest of the cutout
 * itself and slide over the content below it.
 */
val WindowInsets.Companion.pageTop: WindowInsets
    @Composable
    get() = statusBars.union(displayCutout.only(WindowInsetsSides.Top))

/** Shows a header's paper and fade only while content is scrolled under it. */
@Composable
fun rememberTopBarAlpha(listState: LazyListState): Float {
    val isScrolled by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    return animateFloatAsState(
        targetValue = if (isScrolled) 1f else 0f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "topBarAlpha"
    ).value
}

/** How far below a header the fade still covers what scrolls there. */
private val HeaderFadeReach = 36.dp

/** Room under a header for what must rest clear of the fade. Only its last trace reaches further. */
internal val HeaderFadeClearance = 28.dp

/**
 * The paper behind a header. Scrolled content dissolves into it bit by bit instead of ending at an
 * edge: nearly solid behind the title, so that it stays easy to read, and gone [HeaderFadeReach]
 * below. That part is drawn past the header's bounds and takes no room in the layout. [below] is
 * the height of what stands under the header without being part of it; the fade begins after it.
 */
internal fun Modifier.headerFade(paper: Color, alpha: Float = 1f, below: Dp = 0.dp): Modifier = drawBehind {
    if (alpha <= 0f) return@drawBehind
    val edge = size.height + below.toPx()
    val end = edge + HeaderFadeReach.toPx()
    fun stop(fromEdge: Dp, cover: Float) =
        ((edge + fromEdge.toPx()) / end).coerceIn(0f, 1f) to paper.copy(alpha = alpha * cover)
    drawRect(
        brush = Brush.verticalGradient(
            0f to paper.copy(alpha = alpha),
            stop((-42).dp, 0.98f),
            stop((-18).dp, 0.95f),
            stop(0.dp, 0.86f),
            stop(14.dp, 0.5f),
            stop(26.dp, 0.16f),
            1f to paper.copy(alpha = 0f),
            startY = 0f,
            endY = end
        ),
        size = Size(size.width, end)
    )
}

/**
 * [headerFade] for a page whose content ends at the bar's edge instead of running on behind it.
 * It starts solid there, or the cut would show.
 */
private fun Modifier.scrollFadeBelow(paper: Color, alpha: Float): Modifier = drawBehind {
    if (alpha <= 0f) return@drawBehind
    val reach = HeaderFadeReach.toPx()
    drawRect(
        brush = Brush.verticalGradient(
            0f to paper.copy(alpha = alpha),
            14.dp / HeaderFadeReach to paper.copy(alpha = alpha * 0.5f),
            26.dp / HeaderFadeReach to paper.copy(alpha = alpha * 0.16f),
            1f to paper.copy(alpha = 0f),
            startY = size.height,
            endY = size.height + reach
        ),
        topLeft = Offset(0f, size.height),
        size = Size(size.width, reach)
    )
}

/** [backgroundAlpha] is for a page that scrolls, from [rememberTopBarAlpha]. Any other bar stands on the page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BitchatSheetTopBar(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    backgroundAlpha: Float = 0f,
    title: @Composable () -> Unit,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    TopAppBar(
        title = title,
        expandedHeight = PageHeaderHeight,
        navigationIcon = { SheetTopBarNavigation(onClose, navigationIcon) },
        actions = { SheetTopBarActions(onClose, actions) },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = LocalPaperPalette.current.paper.copy(alpha = backgroundAlpha),
            scrolledContainerColor = LocalPaperPalette.current.paper.copy(alpha = backgroundAlpha),
            titleContentColor = LocalPaperPalette.current.ink,
            navigationIconContentColor = LocalPaperPalette.current.ink,
            actionIconContentColor = LocalPaperPalette.current.ink
        ),
        modifier = modifier.scrollFadeBelow(LocalPaperPalette.current.paper, backgroundAlpha)
    )
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BitchatSheetCenterTopBar(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    backgroundAlpha: Float = 0f,
    title: @Composable () -> Unit,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    CenterAlignedTopAppBar(
        title = title,
        expandedHeight = PageHeaderHeight,
        navigationIcon = { SheetTopBarNavigation(onClose, navigationIcon) },
        actions = { SheetTopBarActions(onClose, actions) },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = LocalPaperPalette.current.paper.copy(alpha = backgroundAlpha),
            scrolledContainerColor = LocalPaperPalette.current.paper.copy(alpha = backgroundAlpha),
            titleContentColor = LocalPaperPalette.current.ink,
            navigationIconContentColor = LocalPaperPalette.current.ink,
            actionIconContentColor = LocalPaperPalette.current.ink
        ),
        modifier = modifier.scrollFadeBelow(LocalPaperPalette.current.paper, backgroundAlpha)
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
            color = LocalPaperPalette.current.ink,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            MonoLabel(text = subtitle)
        }
    }
}
