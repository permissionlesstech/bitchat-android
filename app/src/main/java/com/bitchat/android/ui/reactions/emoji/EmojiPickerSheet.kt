package com.bitchat.android.ui.reactions.emoji

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.EmojiFlags
import androidx.compose.material.icons.outlined.EmojiFoodBeverage
import androidx.compose.material.icons.outlined.EmojiNature
import androidx.compose.material.icons.outlined.EmojiObjects
import androidx.compose.material.icons.outlined.EmojiPeople
import androidx.compose.material.icons.outlined.EmojiSymbols
import androidx.compose.material.icons.outlined.EmojiTransportation
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatTextField
import com.bitchat.android.core.ui.component.polished.EmptyState
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Every emoji the device can draw, for reacting with any of them.
 *
 * Opens at half height and grows when scrolled or searched. Emoji in [reactedWith] are this
 * user's reactions already; picking one again takes it back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EmojiPickerSheet(
    reactedWith: Set<String>,
    onEmoji: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val scope = rememberCoroutineScope()
    BitchatBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // The grid scrolls under the navigation bar and keeps its last row clear of it itself.
        contentWindowInsets = { WindowInsets(0) },
    ) {
        val dismiss = LocalSheetDismiss.current ?: onDismiss
        EmojiPicker(
            reactedWith = reactedWith,
            onPick = { emoji ->
                onEmoji(emoji)
                dismiss()
            },
            onSearchFocused = { scope.launch { sheetState.expand() } },
            modifier = Modifier.fillMaxHeight(),
        )
    }
}

/** The picker without its sheet: search, category tabs, and the grid. */
@Composable
internal fun EmojiPicker(
    reactedWith: Set<String>,
    onPick: (String) -> Unit,
    onSearchFocused: () -> Unit,
    modifier: Modifier = Modifier,
    loadCatalog: suspend (android.content.Context) -> EmojiCatalog = EmojiCatalog::load,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val catalog by produceState<EmojiCatalog?>(null, context) { value = loadCatalog(context) }
    val history = remember(context) { EmojiPickerHistory.from(context) }
    var query by rememberSaveable { mutableStateOf("") }
    val gridState = rememberLazyGridState()
    val tones = remember { SkinTonePopupState() }
    val scope = rememberCoroutineScope()

    // Read once per opening, so the grid does not reshuffle under the finger.
    val content = remember(catalog) {
        catalog?.let { PickerContent.browse(it, history.recent(), history::preferredForm) }
    }
    val results = remember(catalog, query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) null else catalog?.let { PickerContent.results(it.search(trimmed), history::preferredForm) }
    }
    val shown = results ?: content

    val pick: (String) -> Unit = { emoji ->
        tones.close()
        history.recordUse(emoji, catalog?.choiceFor(emoji))
        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
        onPick(emoji)
    }

    LaunchedEffect(results != null) { gridState.scrollToItem(0) }

    // The sheet already draws the grabber; the picker starts with its search field.
    Column(modifier.fillMaxWidth()) {
        EmojiSearchField(
            query = query,
            onQueryChange = {
                tones.close()
                query = it
            },
            onFocused = onSearchFocused,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        )
        AnimatedVisibility(
            visible = results == null && content != null,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically(tween(BitchatMotion.STANDARD_MS)),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically(tween(BitchatMotion.STANDARD_MS)),
        ) {
            if (content != null) {
                CategoryTabs(content = content, gridState = gridState, onSelect = tones::close)
            }
        }
        if (shown != null) {
            EmojiGrid(
                content = shown,
                isSearch = results != null,
                query = query.trim(),
                reactedWith = reactedWith,
                gridState = gridState,
                tones = tones,
                onPick = pick,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

// MARK: - Content

/** A grid row: a section label or one emoji. */
internal sealed interface PickerItem {
    val key: String

    data class Label(val category: EmojiCategory?, val count: Int) : PickerItem {
        override val key = "label:${category ?: "results"}"
    }

    data class Cell(val choice: EmojiChoice, val shown: String, val category: EmojiCategory?) : PickerItem {
        override val key = "${category ?: "results"}:$shown"
    }
}

/** What the grid shows, and where each section starts in it. */
internal class PickerContent(
    val items: List<PickerItem>,
    val categories: List<EmojiCategory>,
    val sectionStarts: IntArray,
) {
    /** The section [index] belongs to. */
    fun sectionAt(index: Int): Int {
        var section = 0
        while (section + 1 < sectionStarts.size && sectionStarts[section + 1] <= index) section++
        return section
    }

    companion object {
        /** Recently used first, then every category. */
        fun browse(
            catalog: EmojiCatalog,
            recent: List<String>,
            preferredForm: (EmojiChoice) -> String,
        ): PickerContent {
            val items = ArrayList<PickerItem>()
            val categories = ArrayList<EmojiCategory>()
            val starts = ArrayList<Int>()
            fun section(category: EmojiCategory, cells: List<PickerItem.Cell>) {
                if (cells.isEmpty()) return
                categories += category
                starts += items.size
                items += PickerItem.Label(category, cells.size)
                items += cells
            }
            section(
                EmojiCategory.RECENT,
                recent.mapNotNull { emoji ->
                    catalog.choiceFor(emoji)?.let { PickerItem.Cell(it, emoji, EmojiCategory.RECENT) }
                }.distinctBy { it.shown },
            )
            for (catalogSection in catalog.sections) {
                section(
                    catalogSection.category,
                    catalogSection.choices
                        .map { PickerItem.Cell(it, preferredForm(it), catalogSection.category) }
                        .distinctBy { it.shown },
                )
            }
            return PickerContent(items, categories, starts.toIntArray())
        }

        fun results(choices: List<EmojiChoice>, preferredForm: (EmojiChoice) -> String): PickerContent {
            val cells = choices.map { PickerItem.Cell(it, preferredForm(it), null) }.distinctBy { it.shown }
            val items = if (cells.isEmpty()) emptyList() else listOf(PickerItem.Label(null, cells.size)) + cells
            return PickerContent(items, emptyList(), IntArray(0))
        }
    }
}

// MARK: - Chrome

private val GridPadding = 10.dp
private val TabRowHeight = 44.dp
private val CellMinSize = 46.dp
private val EmojiSize = 28.dp

@Composable
private fun EmojiSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBitchatPalette.current
    val focusManager = LocalFocusManager.current
    val clearLabel = stringResource(R.string.cd_clear_search)

    BitchatTextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = stringResource(R.string.emoji_search_hint),
        singleLine = true,
        leadingIcon = {
            Icon(
                Icons.Outlined.Search,
                contentDescription = null,
                tint = palette.textTertiary,
                modifier = Modifier.size(20.dp),
            )
        },
        trailingIcon = {
            AnimatedVisibility(
                visible = query.isNotEmpty(),
                enter = fadeIn(tween(BitchatMotion.QUICK_MS)) + scaleIn(initialScale = 0.6f),
                exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + scaleOut(targetScale = 0.6f),
            ) {
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClickLabel = clearLabel, role = Role.Button) { onQueryChange("") },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(20.dp)
                            .background(palette.textTertiary, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = clearLabel,
                            tint = palette.inputSurface,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        },
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Search,
        ),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        modifier = modifier
            .fillMaxWidth()
            .testTag(EMOJI_SEARCH_TAG)
            .onFocusChanged { if (it.hasFocus) onFocused() },
    )
}

/**
 * One tab per section. The highlight follows the grid as it scrolls and jumps with a tap; while
 * a tap's scroll is under way it stays on the tapped tab instead of passing every one in between.
 */
@Composable
private fun CategoryTabs(
    content: PickerContent,
    gridState: LazyGridState,
    onSelect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var tapped by remember(content) { mutableStateOf<Int?>(null) }
    val scrolled by remember(content, gridState) {
        derivedStateOf { content.sectionAt(gridState.firstVisibleItemIndex) }
    }
    val selected = tapped ?: scrolled

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 2.dp)
            .height(TabRowHeight)
    ) {
        val tabWidth = maxWidth / content.categories.size
        val pillWidth = minOf(tabWidth - 2.dp, 40.dp)
        val pillX by animateDpAsState(
            tabWidth * selected + (tabWidth - pillWidth) / 2,
            spring(dampingRatio = 0.82f, stiffness = 700f),
            label = "tabPill",
        )
        Box(
            Modifier
                .offset { IntOffset(pillX.roundToPx(), 0) }
                .size(pillWidth, 34.dp)
                .align(Alignment.CenterStart)
                .background(colors.primary.copy(alpha = 0.16f), CircleShape)
        )
        Row(Modifier.fillMaxSize()) {
            content.categories.forEachIndexed { index, category ->
                val isSelected = index == selected
                val tint by animateColorAsState(
                    if (isSelected) colors.primary else colors.onSurfaceVariant,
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
                            indication = ripple(bounded = false, radius = 20.dp),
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
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
        }
    }
}

// MARK: - Grid

@Composable
private fun EmojiGrid(
    content: PickerContent,
    isSearch: Boolean,
    query: String,
    reactedWith: Set<String>,
    gridState: LazyGridState,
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
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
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
                content.items,
                key = { it.key },
                span = { if (it is PickerItem.Label) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                contentType = { if (it is PickerItem.Label) 0 else 1 },
            ) { item ->
                when (item) {
                    is PickerItem.Label -> SectionLabel(item, isSearch)
                    is PickerItem.Cell -> EmojiCell(
                        item = item,
                        isMine = item.isIn(reactedWith),
                        tones = tones,
                        onPick = onPick,
                    )
                }
            }
        }

        if (isSearch && content.items.isEmpty()) {
            EmptyState(
                icon = Icons.Outlined.SearchOff,
                title = stringResource(R.string.emoji_search_empty, query),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 24.dp),
            )
        }

        // Emoji fade out under the gesture bar instead of being cut by it.
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(bottomInset + 20.dp)
                .background(
                    Brush.verticalGradient(
                        0f to LocalBitchatPalette.current.groupedBackground.copy(alpha = 0f),
                        1f to LocalBitchatPalette.current.groupedBackground,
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
private fun SectionLabel(label: PickerItem.Label, isSearch: Boolean) {
    val title = if (label.category == null) stringResource(R.string.emoji_search_results)
    else stringResource(label.category.title)
    val primary = MaterialTheme.colorScheme.primary
    Text(
        text = buildAnnotatedString {
            append(title)
            if (isSearch) withStyle(SpanStyle(color = primary)) { append("  ${label.count}") }
        },
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
            .semantics { heading() }
            .padding(start = 8.dp, end = 8.dp, top = 16.dp, bottom = 6.dp),
    )
}

/**
 * One emoji. A tap picks it. Holding opens its variants, if it has any; sliding onto one and
 * letting go picks it, and letting go without sliding leaves them open for a tap.
 */
@Composable
private fun EmojiCell(
    item: PickerItem.Cell,
    isMine: Boolean,
    tones: SkinTonePopupState,
    onPick: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (pressed) 0.8f else 1f,
        spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessHigh),
        label = "emojiPress",
    )
    val placement = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val hasVariants = item.choice.variants.isNotEmpty()
    val variantsLabel = stringResource(R.string.cd_emoji_variants)
    val shape = RoundedCornerShape(12.dp)

    fun openVariants(): Boolean {
        val cell = placement[0]?.takeIf { it.isAttached } ?: return false
        val host = tones.host?.takeIf { it.isAttached } ?: return false
        tones.open(item.choice, item.shown, host.localBoundingBoxOf(cell))
        return tones.isOpen
    }

    Box(
        Modifier
            .aspectRatio(1f)
            .padding(1.dp)
            .onPlaced { placement[0] = it }
            .then(
                // Your reactions sit on a soft green tile; picking one again takes it back.
                if (isMine) Modifier.background(colors.primary.copy(alpha = 0.2f), shape) else Modifier
            )
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick { onPick(item.shown); true }
                if (hasVariants) onLongClick(variantsLabel) { openVariants() }
            }
            .pointerInput(item.shown, hasVariants) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    pressed = true
                    var cancelled = false
                    val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        waitForUpOrCancellation().also { if (it == null) cancelled = true }
                    }
                    when {
                        up != null -> {
                            pressed = false
                            up.consume()
                            onPick(item.shown)
                        }
                        // The grid took the touch to scroll.
                        cancelled -> pressed = false
                        !hasVariants || !openVariants() -> {
                            val release = waitForUpOrCancellation()
                            pressed = false
                            if (release != null) {
                                release.consume()
                                onPick(item.shown)
                            }
                        }
                        else -> {
                            pressed = false
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                val cell = placement[0]
                                val host = tones.host
                                if (cell != null && host != null && cell.isAttached && host.isAttached &&
                                    tones.hover(host.localPositionOf(cell, change.position))
                                ) {
                                    haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                }
                                change.consume()
                                if (!change.pressed) break
                            }
                            tones.release()?.let(onPick)
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        EmojiGlyph(
            item.shown,
            Modifier.graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        )
    }
}

@Composable
private fun EmojiGlyph(emoji: String, modifier: Modifier = Modifier, size: Dp = EmojiSize) {
    // Sized in dp, not sp: large system text would otherwise overflow every cell.
    val fontSize = with(LocalDensity.current) { size.toSp() }
    Text(
        emoji,
        style = TextStyle(
            fontSize = fontSize,
            lineHeight = fontSize,
            textAlign = TextAlign.Center,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
        ),
        maxLines = 1,
        softWrap = false,
        modifier = modifier,
    )
}

@Composable
private fun SkinTonePopup(state: SkinTonePopupState, onPick: (String) -> Unit) {
    val choice = state.choice ?: return
    val layout = state.layout ?: return
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val appear = remember(choice) { Animatable(0f) }
    LaunchedEffect(choice) { appear.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 900f)) }
    BackHandler { state.close() }

    // A tap anywhere else closes it.
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { state.close() } }
    )
    val bounds = layout.bounds
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (colors.background.luminance() < 0.5f) colors.surfaceContainerHigh else LocalBitchatPalette.current.card,
        shadowElevation = 12.dp,
        modifier = Modifier
            .offset { IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()) }
            .size(with(density) { bounds.width.toDp() }, with(density) { bounds.height.toDp() })
            .graphicsLayer {
                val progress = appear.value
                alpha = progress.coerceIn(0f, 1f)
                scaleX = 0.8f + 0.2f * progress
                scaleY = 0.8f + 0.2f * progress
                transformOrigin = TransformOrigin(layout.anchorFraction, if (layout.below) 0f else 1f)
            },
    ) {
        Box {
            choice.variants.forEachIndexed { index, variant ->
                val slot = layout.slots[index]
                val isHovered = index == state.hovered
                val isCurrent = variant == state.current
                val lift by animateFloatAsState(
                    if (isHovered) 1.18f else 1f,
                    spring(dampingRatio = 0.6f, stiffness = 900f),
                    label = "toneLift",
                )
                val slotShape = RoundedCornerShape(12.dp)
                Box(
                    Modifier
                        .offset { IntOffset((slot.left - bounds.left).roundToInt(), (slot.top - bounds.top).roundToInt()) }
                        .size(with(density) { slot.width.toDp() })
                        .clip(slotShape)
                        .then(
                            when {
                                isHovered -> Modifier.background(colors.primary.copy(alpha = 0.24f), slotShape)
                                isCurrent -> Modifier.background(colors.surfaceContainerHighest, slotShape)
                                else -> Modifier
                            }
                        )
                        .clickable { onPick(variant) },
                    contentAlignment = Alignment.Center,
                ) {
                    EmojiGlyph(
                        variant,
                        Modifier.graphicsLayer {
                            scaleX = lift
                            scaleY = lift
                        },
                        size = 30.dp,
                    )
                }
            }
        }
    }
}

private val EmojiCategory.icon: ImageVector
    get() = when (this) {
        EmojiCategory.RECENT -> Icons.Outlined.Schedule
        EmojiCategory.SMILEYS -> Icons.Outlined.EmojiEmotions
        EmojiCategory.PEOPLE -> Icons.Outlined.EmojiPeople
        EmojiCategory.ANIMALS -> Icons.Outlined.EmojiNature
        EmojiCategory.FOOD -> Icons.Outlined.EmojiFoodBeverage
        EmojiCategory.TRAVEL -> Icons.Outlined.EmojiTransportation
        EmojiCategory.ACTIVITY -> Icons.Outlined.EmojiEvents
        EmojiCategory.OBJECTS -> Icons.Outlined.EmojiObjects
        EmojiCategory.SYMBOLS -> Icons.Outlined.EmojiSymbols
        EmojiCategory.FLAGS -> Icons.Outlined.EmojiFlags
    }

private val EmojiCategory.title: Int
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

internal const val EMOJI_GRID_TAG = "emoji_picker_grid"
internal const val EMOJI_SEARCH_TAG = "emoji_picker_search"
