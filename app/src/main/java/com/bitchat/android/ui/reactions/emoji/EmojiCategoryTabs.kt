package com.bitchat.android.ui.reactions.emoji

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.animatePaperColorAsState
import kotlinx.coroutines.launch

/**
 * One tab per section. The highlight follows the grid as it scrolls and jumps with a tap; while
 * a tap's scroll is under way it stays on the tapped tab instead of passing every one in between.
 */
@Composable
internal fun CategoryTabs(
    content: PickerContent,
    gridState: LazyGridState,
    onSelect: () -> Unit,
) {
    val palette = LocalPaperPalette.current
    val scope = rememberCoroutineScope()
    var tapped by remember(content) { mutableStateOf<Int?>(null) }
    val scrolled by remember(content, gridState) {
        derivedStateOf { content.sectionAt(gridState.firstVisibleItemIndex) }
    }
    val selected = tapped ?: scrolled

    // One sunken track, the current section lifted out of it as a small white card, the way
    // segmented choices look everywhere else.
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(start = PaperSpacing.Screen, end = PaperSpacing.Screen, top = 12.dp, bottom = 8.dp)
            .height(48.dp)
            .background(palette.sunken, PaperShapes.Pill)
            .padding(horizontal = 4.dp)
    ) {
        val tabWidth = maxWidth / content.categories.size
        val pillX by animateDpAsState(
            tabWidth * selected,
            spring(dampingRatio = 0.82f, stiffness = 700f),
            label = "tabPill",
        )
        Box(
            Modifier
                .offset { IntOffset(pillX.roundToPx(), 0) }
                .size(tabWidth, maxHeight)
                .align(Alignment.CenterStart)
                // A tab answers across the whole track; only its card keeps clear of the edge.
                .padding(vertical = 4.dp)
                .paperSurface(palette, PaperShapes.Pill, palette.card, PaperElevation.Raised)
        )
        Row(Modifier.fillMaxSize()) {
            content.categories.forEachIndexed { index, category ->
                val isSelected = index == selected
                val tint by animatePaperColorAsState(
                    if (isSelected) palette.ink else palette.inkFaint,
                    tween(BitchatMotion.QUICK_MS),
                    label = "tabTint",
                )
                Box(
                    Modifier
                        .width(tabWidth)
                        .fillMaxHeight()
                        .selectable(
                            selected = isSelected,
                            role = Role.Tab,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = ripple(bounded = false, radius = 20.dp, color = palette.ink),
                        ) {
                            onSelect()
                            tapped = index
                            scope.launch {
                                // Ends early if a finger takes over the grid; either way the
                                // scroll position rules the highlight again afterwards.
                                try {
                                    gridState.animateScrollToItem(content.sectionStarts[index])
                                } finally {
                                    if (tapped == index) tapped = null
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        category.icon,
                        contentDescription = stringResource(category.title),
                        tint = tint,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
        }
    }
}

private val EmojiCategory.icon: ImageVector
    get() = when (this) {
        EmojiCategory.RECENT -> PaperIcons.Clock
        EmojiCategory.SMILEYS -> PaperIcons.Smile
        EmojiCategory.PEOPLE -> PaperIcons.PersonStanding
        EmojiCategory.ANIMALS -> PaperIcons.Leaf
        EmojiCategory.FOOD -> PaperIcons.Utensils
        EmojiCategory.TRAVEL -> PaperIcons.Car
        EmojiCategory.ACTIVITY -> PaperIcons.Trophy
        EmojiCategory.OBJECTS -> PaperIcons.Lightbulb
        EmojiCategory.SYMBOLS -> PaperIcons.Heart
        EmojiCategory.FLAGS -> PaperIcons.Flag
    }

internal val EmojiCategory.title: Int
    get() = when (this) {
        EmojiCategory.RECENT -> R.string.emoji_category_recent
        EmojiCategory.SMILEYS -> R.string.emoji_category_smileys
        EmojiCategory.PEOPLE -> R.string.emoji_category_people
        EmojiCategory.ANIMALS -> R.string.emoji_category_animals
        EmojiCategory.FOOD -> R.string.emoji_category_food
        EmojiCategory.TRAVEL -> R.string.emoji_category_travel
        EmojiCategory.ACTIVITY -> R.string.emoji_category_activity
        EmojiCategory.OBJECTS -> R.string.emoji_category_objects
        EmojiCategory.SYMBOLS -> R.string.emoji_category_symbols
        EmojiCategory.FLAGS -> R.string.emoji_category_flags
    }
