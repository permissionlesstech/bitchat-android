package com.bitchat.android.ui.reactions.emoji

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

private val GridPadding = 10.dp
private val CellMinSize = 46.dp

@Composable
internal fun EmojiGrid(
    page: PickerPage?,
    reactedWith: Set<String>,
    tones: SkinTonePopupState,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val bottomInset = WindowInsets.navigationBars.union(WindowInsets.ime)
        .asPaddingValues()
        .calculateBottomPadding()
    tones.metrics = remember(density) {
        with(density) {
            VariantPopupMetrics(
                slot = 44.dp.toPx(),
                gap = 2.dp.toPx(),
                padding = 5.dp.toPx(),
                margin = 8.dp.toPx(),
                offset = 6.dp.toPx(),
            )
        }
    }

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .onPlaced { tones.host = it }
    ) {
        val columns = ((maxWidth - GridPadding * 2) / CellMinSize).toInt().coerceIn(6, 10)
        PaperSwap(page, Modifier.fillMaxSize(), contentKey = { it?.isSearch }) { shown ->
            // Of full size before there is anything to show, so that the emoji only fade in.
            Box(Modifier.fillMaxSize()) {
                if (shown == null) return@Box
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = shown.gridState,
                    userScrollEnabled = !tones.isOpen,
                    contentPadding = PaddingValues(
                        start = GridPadding,
                        end = GridPadding,
                        bottom = bottomInset + 16.dp,
                    ),
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(EMOJI_GRID_TAG),
                ) {
                    items(
                        shown.content.items,
                        key = { it.key },
                        span = { if (it is PickerItem.Label) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                        contentType = { if (it is PickerItem.Label) 0 else 1 },
                    ) { item ->
                        // Each letter finds others. Without a search nothing changes place.
                        val motion = if (shown.isSearch) {
                            Modifier.animateItem(
                                fadeInSpec = tween(BitchatMotion.STANDARD_MS),
                                placementSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                                fadeOutSpec = tween(BitchatMotion.QUICK_MS),
                            )
                        } else {
                            Modifier
                        }
                        when (item) {
                            is PickerItem.Label -> SectionLabel(item, shown.isSearch, motion)
                            is PickerItem.Cell -> EmojiCell(
                                item = item,
                                isMine = item.isIn(reactedWith),
                                tones = tones,
                                onPick = onPick,
                                modifier = motion,
                            )
                        }
                    }
                }

                PaperReveal(
                    shown.query.takeIf { shown.isSearch && shown.content.items.isEmpty() },
                    Modifier.align(Alignment.TopCenter),
                    PaperRevealStyle.Overlay,
                ) { query ->
                    PaperEmptyState(
                        icon = PaperIcons.Search,
                        title = stringResource(R.string.emoji_search_empty, query),
                        modifier = Modifier.padding(top = 24.dp),
                    )
                }
            }
        }

        // Emoji fade out under the gesture bar instead of being cut by it.
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(bottomInset + 20.dp)
                .background(
                    Brush.verticalGradient(
                        0f to LocalPaperPalette.current.paper.copy(alpha = 0f),
                        1f to LocalPaperPalette.current.paper,
                    )
                )
        )

        SkinTonePopup(tones, onPick)
    }
}

private fun PickerItem.Cell.isIn(reactions: Set<String>): Boolean =
    reactions.isNotEmpty() && (
        shown in reactions || choice.emoji in reactions || choice.variants.any { it in reactions }
        )

@Composable
private fun SectionLabel(label: PickerItem.Label, isSearch: Boolean, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    val title = if (label.category == null) stringResource(R.string.emoji_search_results)
    else stringResource(label.category.title)
    Text(
        text = buildAnnotatedString {
            append(title.uppercase())
            if (isSearch) withStyle(SpanStyle(color = palette.ink)) { append("  ${label.count}") }
        },
        style = PaperType.monoSection,
        color = palette.inkFaint,
        maxLines = 1,
        modifier = modifier
            .semantics { heading() }
            .padding(start = 8.dp, end = 8.dp, top = 16.dp, bottom = 6.dp),
    )
}

internal const val EMOJI_GRID_TAG = "emoji_picker_grid"
