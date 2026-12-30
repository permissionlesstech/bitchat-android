package com.bitchat.android.ui.placefeed

import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.nostr.placefeed.PlaceFeedFilter
import com.bitchat.android.nostr.placefeed.PlaceFeedSort
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Filters scroll on the left, the sort toggle is pinned on the right. Edge fades appear only
 * while there is more to scroll, so a partly hidden chip always reads as "scroll for more"
 * rather than as something clipped by accident.
 *
 * The rail is taller than a chip so the white chips' soft shadows are not clipped.
 */
@Composable
internal fun FeedRail(query: PlaceFeedQuery) {
    val scrollState = rememberScrollState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = FeedRailHeight)
        ) {
            Row(
                modifier = Modifier
                    // Its own height, not the column's: the rail only grows for larger text.
                    .heightIn(min = FeedRailHeight)
                    .horizontalScroll(scrollState)
                    .padding(start = PlaceFeedHorizontalPadding, end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PlaceFeedFilter.entries.forEach { filter ->
                    PlaceFeedChip(
                        text = filter.label(),
                        selected = query.filter == filter,
                        onClick = { query.onFilterChange(filter) }
                    )
                }
            }
            EdgeFade(visible = scrollState.canScrollBackward, alignStart = true)
            EdgeFade(visible = scrollState.canScrollForward, alignStart = false)
        }
        val next = if (query.sort == PlaceFeedSort.LATEST) PlaceFeedSort.TOP else PlaceFeedSort.LATEST
        // The sort toggle is an action, not a filter: it sits flat on a sunken well.
        PlaceFeedChip(
            text = query.sort.label(),
            selected = false,
            icon = PaperIcons.ArrowUpDown,
            restingColor = LocalPaperPalette.current.sunken,
            role = Role.Button,
            onClickLabel = stringResource(R.string.place_feed_sort_toggle, next.label()),
            onClick = { query.onSortChange(next) },
            // Clear of the filters' fade, so a chip scrolling past never looks tucked under it.
            modifier = Modifier.padding(start = 6.dp, end = PlaceFeedHorizontalPadding)
        )
    }
}

private val FeedRailHeight = PlaceFeedChipHeight + 16.dp

@Composable
private fun BoxScope.EdgeFade(visible: Boolean, alignStart: Boolean) {
    // As tall as the rail, whatever its height, and never taller.
    Box(
        modifier = Modifier.matchParentSize(),
        contentAlignment = if (alignStart) Alignment.CenterStart else Alignment.CenterEnd
    ) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(BitchatMotion.QUICK_MS)),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
    ) {
        val paper = LocalPaperPalette.current.paper
        // The gradient runs left to right whatever the layout direction is.
        val fadesFromLeft = alignStart != (LocalLayoutDirection.current == LayoutDirection.Rtl)
        val colors = if (fadesFromLeft) {
            listOf(paper, paper.copy(alpha = 0f))
        } else {
            listOf(paper.copy(alpha = 0f), paper)
        }
        Box(
            modifier = Modifier
                .width(28.dp)
                .fillMaxHeight()
                .background(Brush.horizontalGradient(colors))
        )
    }
    }
}
