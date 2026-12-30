package com.bitchat.android.ui.reactions

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.component.paper.PaperMenuItems
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.ReactionTargets
import com.bitchat.android.ui.reactions.emoji.EmojiPickerSheet
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlin.math.roundToInt

private val MaxSlotWidth = 46.dp
private val MenuWidth = 248.dp
/** Icons sit a step behind their label, so the words still lead. */
private val EdgeMargin = 12.dp
private val Gap = 8.dp

/**
 * Emoji bar and message menu, plus the full emoji picker behind the bar's "+".
 *
 * Place it last in the box that fills the conversation's window, so it covers the bars as well.
 */
@Composable
fun ReactionPickerHost(
    state: ReactionPickerState,
    menuActions: @Composable (BitchatMessage) -> List<PaperMenuAction>,
    onReact: (BitchatMessage, String) -> Unit,
    modifier: Modifier = Modifier,
    /** False where the other side cannot receive reactions; the menu still opens. */
    reactionsEnabled: Boolean = true,
) {
    var choosingAnyFor by remember { mutableStateOf<BitchatMessage?>(null) }
    val haptic = LocalHapticFeedback.current

    ReactionPickerOverlay(
        state = state,
        menuActions = menuActions,
        onEmoji = { message, emoji ->
            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            onReact(message, emoji)
        },
        onMore = { choosingAnyFor = it },
        modifier = modifier,
        reactionsEnabled = reactionsEnabled,
    )

    choosingAnyFor?.let { message ->
        EmojiPickerSheet(
            reactedWith = remember(message, state.summary) {
                state.summary.byMessageID[message.id].orEmpty()
                    .filter { it.isMine }
                    .mapTo(HashSet()) { it.emoji }
            },
            onEmoji = { onReact(message, it) },
            onDismiss = { choosingAnyFor = null },
        )
    }
}

@Composable
private fun ReactionPickerOverlay(
    state: ReactionPickerState,
    menuActions: @Composable (BitchatMessage) -> List<PaperMenuAction>,
    onEmoji: (BitchatMessage, String) -> Unit,
    onMore: (BitchatMessage) -> Unit,
    modifier: Modifier,
    reactionsEnabled: Boolean,
) {
    val transition = updateTransition(state.target, label = "reactionPicker")
    val message = transition.targetState ?: transition.currentState ?: return
    val isOpen = transition.targetState != null
    val progress = transition.animateFloat(
        transitionSpec = {
            if (targetState == null) tween(BitchatMotion.QUICK_MS)
            else spring(dampingRatio = 0.72f, stiffness = 900f)
        },
        label = "reactionPickerProgress",
    ) { if (it == null) 0f else 1f }

    val canReact = remember(message, reactionsEnabled) {
        reactionsEnabled && ReactionTargets.targetID(message) != null
    }
    val choose: (Int) -> Unit = { index ->
        val emoji = MessageReactionCodec.QUICK_REACTIONS.getOrNull(index)
        state.dismiss()
        if (canReact) {
            if (emoji != null) onEmoji(message, emoji) else onMore(message)
        }
    }
    SideEffect { state.onSlotChosen = choose }

    val haptic = LocalHapticFeedback.current
    LaunchedEffect(state.hovered, state.isHolding) {
        if (state.isHolding && state.hovered >= 0) {
            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
        }
    }

    BackHandler(enabled = isOpen) { state.dismiss() }

    val mine = remember(state.summary, message.id) {
        state.summary.byMessageID[message.id].orEmpty()
            .filter { it.isMine }
            .mapTo(HashSet()) { it.emoji }
    }
    val actions = menuActions(message)

    val coordinates = remember { mutableStateOf<LayoutCoordinates?>(null) }
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .zIndex(10f)
            .onGloballyPositioned { coordinates.value = it }
            // Paper, not black: the rest of the conversation fades back into the page.
            .fadesAroundRow(state, coordinates, progress, LocalPaperPalette.current.paper)
            .then(
                if (isOpen) {
                    Modifier.pointerInput(state) { detectTapGestures { state.dismiss() } }
                } else {
                    Modifier
                }
            )
            // Screen readers reach the choices before the conversation underneath.
            .semantics {
                isTraversalGroup = true
                traversalIndex = -1f
            }
            .testTag(REACTION_PICKER_TAG),
    ) {
        val slotCount = MessageReactionCodec.QUICK_REACTIONS.size + 1
        val slotWidth = minOf(MaxSlotWidth, (maxWidth - EdgeMargin * 2 - ReactionBarPadding * 2) / slotCount)
        val alignRight = state.alignEnd != (LocalLayoutDirection.current == LayoutDirection.Rtl)
        val origin = TransformOrigin(if (alignRight) 0.9f else 0.1f, 1f)

        ReactionPickerLayout(
            state = state,
            isOpen = isOpen,
            alignRight = alignRight,
            slotCount = slotCount,
            slotWidth = slotWidth,
            coordinates = coordinates,
            barContent = {
                Box(
                    Modifier.graphicsLayer {
                        alpha = progress.value.coerceIn(0f, 1f)
                        scaleX = 0.7f + 0.3f * progress.value
                        scaleY = scaleX
                        transformOrigin = origin
                    }
                ) {
                    if (canReact) {
                        ReactionBar(
                            state = state,
                            slotWidth = slotWidth,
                            mine = mine,
                            enabled = isOpen,
                            onChoose = choose,
                        )
                    }
                }
            },
            menuContent = {
                Box(
                    Modifier.graphicsLayer {
                        alpha = progress.value.coerceIn(0f, 1f)
                        scaleX = 0.85f + 0.15f * progress.value
                        scaleY = scaleX
                        transformOrigin = TransformOrigin(origin.pivotFractionX, 0f)
                    }
                ) {
                    MessageMenu(actions, enabled = isOpen, onDone = state::dismiss)
                }
            },
        )
    }
}

/**
 * Fading everything except the message's own row toward the background reads as the
 * message being lifted, without having to know the shape of each kind of message.
 */
private fun Modifier.fadesAroundRow(
    state: ReactionPickerState,
    coordinates: State<LayoutCoordinates?>,
    progress: State<Float>,
    scrim: Color,
): Modifier = drawBehind {
    val row = state.rowBounds ?: return@drawBehind
    val origin = coordinates.value?.takeIf { it.isAttached }?.positionInRoot()
        ?: return@drawBehind
    // Only the visible part of the row: what runs on behind the header or composer
    // must not cut a lit strip out of them.
    val view = state.viewport ?: row
    val top = (maxOf(row.top, view.top) - origin.y).coerceIn(0f, size.height)
    val bottom = (minOf(row.bottom, view.bottom) - origin.y).coerceIn(top, size.height)
    val color = scrim.copy(alpha = 0.72f * progress.value.coerceIn(0f, 1f))
    drawRect(color, size = Size(size.width, top))
    drawRect(color, topLeft = Offset(0f, bottom), size = Size(size.width, size.height - bottom))
}

/**
 * Puts the emoji bar and the menu around the picked message, within what the screen leaves free,
 * and tells [state] where the slots ended up and how far the conversation has to rise.
 */
@Composable
private fun ReactionPickerLayout(
    state: ReactionPickerState,
    isOpen: Boolean,
    alignRight: Boolean,
    slotCount: Int,
    slotWidth: Dp,
    coordinates: State<LayoutCoordinates?>,
    barContent: @Composable () -> Unit,
    menuContent: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val safeInsets = WindowInsets.safeDrawing
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Layout(
        content = {
            barContent()
            menuContent()
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val root = coordinates.value?.takeIf { it.isAttached }
        val originInRoot = root?.positionInRoot() ?: Offset.Zero
        val rootHeight = root?.findRootCoordinates()?.size?.height ?: constraints.maxHeight
        val margin = Gap.toPx()
        val safeTop = (safeInsets.getTop(density) - originInRoot.y).coerceAtLeast(0f) + margin
        val bottomInset = safeInsets.getBottom(density) -
            (rootHeight - originInRoot.y - constraints.maxHeight)
        val safeBottom = constraints.maxHeight - bottomInset.coerceAtLeast(0f) - margin

        val bar = measurables[0].measure(loose)
        val menuSpace = (safeBottom - safeTop - bar.height - margin).roundToInt().coerceAtLeast(0)
        val menu = measurables[1].measure(loose.copy(maxHeight = menuSpace))

        layout(constraints.maxWidth, constraints.maxHeight) {
            val row = state.rowBounds?.translate(-originInRoot.x, -originInRoot.y)
                ?: return@layout
            if (isOpen) {
                // From where the row rests, so the lift does not chase its own effect.
                val resting = row.translate(0f, state.appliedLift)
                state.lift = reactionPickerLift(
                    rowTop = resting.top,
                    rowBottom = resting.bottom,
                    barHeight = bar.height.toFloat(),
                    menuHeight = menu.height.toFloat(),
                    safeTop = safeTop,
                    safeBottom = safeBottom,
                    gap = margin,
                )
            }
            val placement = placeReactionPicker(
                rowTop = row.top,
                rowBottom = row.bottom,
                barHeight = bar.height.toFloat(),
                menuHeight = menu.height.toFloat(),
                safeTop = safeTop,
                safeBottom = safeBottom,
                gap = margin,
            )
            val edge = EdgeMargin.roundToPx()
            fun x(width: Int) = if (alignRight) constraints.maxWidth - width - edge else edge
            val barX = x(bar.width)
            bar.place(barX, placement.barTop.roundToInt())
            menu.place(x(menu.width), placement.menuTop.roundToInt())

            if (bar.width > 0) {
                val left = originInRoot.x + barX
                val top = originInRoot.y + placement.barTop
                val slot = slotWidth.toPx()
                state.slots = ReactionSlots(
                    bar = Rect(left, top, left + bar.width, top + bar.height),
                    centersX = List(slotCount) { index ->
                        val visual = if (isRtl) slotCount - 1 - index else index
                        left + ReactionBarPadding.toPx() + slot * (visual + 0.5f)
                    },
                )
            }
        }
    }
}

@Composable
private fun MessageMenu(
    actions: List<PaperMenuAction>,
    enabled: Boolean,
    onDone: () -> Unit,
) {
    if (actions.isEmpty()) return
    val palette = LocalPaperPalette.current
    Column(
        Modifier
            .width(MenuWidth)
            .paperSurface(palette, PaperShapes.CardSmall, palette.card, PaperElevation.Floating)
            .verticalScroll(rememberScrollState())
            .padding(vertical = 4.dp)
    ) {
        PaperMenuItems(
            actions = actions.map { action ->
                action.copy(
                    onClick = {
                        onDone()
                        action.onClick()
                    }
                )
            },
            enabled = enabled
        )
    }
}

internal const val REACTION_PICKER_TAG = "reaction-picker"
