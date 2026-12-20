package com.bitchat.android.ui.reactions

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.bitchat.android.R
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.ReactionTargets
import com.bitchat.android.ui.reactions.emoji.EmojiPickerSheet
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import kotlin.math.roundToInt

/** One row of the menu shown with the emoji bar. */
data class MessageMenuAction(
    val title: String,
    val color: Color,
    val onClick: () -> Unit,
    /** Drawn before [title] so the action reads at a glance. */
    val icon: ImageVector? = null,
)

private val BarHeight = 52.dp
private val BarPadding = 6.dp
private val MaxSlotWidth = 46.dp
private val MenuWidth = 250.dp
private val MenuCorner = 16.dp
private val MenuRowHeight = 48.dp
private val MenuIconSize = 20.dp
private val MenuIconGap = 14.dp
/** Row dividers start under the label, past the icon column. */
private val MenuDividerInset = 16.dp + MenuIconSize + MenuIconGap
/** The band that sets destructive actions apart from the rest. */
private val MenuGroupGap = 6.dp
/** Lifts the bar and the menu off the dimmed conversation. */
private val FloatingElevation = 12.dp
private val EdgeMargin = 12.dp
private val Gap = 8.dp
/** Far enough that the chosen emoji clears the fingertip covering its slot. */
private val HoverLift = 38.dp
private val MaxLean = 8.dp

/**
 * Emoji bar and message menu, plus the full emoji picker behind the bar's "+".
 *
 * Place it last in the box that fills the conversation's window, so it covers the bars as well.
 */
@Composable
fun ReactionPickerHost(
    state: ReactionPickerState,
    menuActions: @Composable (BitchatMessage) -> List<MessageMenuAction>,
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
    menuActions: @Composable (BitchatMessage) -> List<MessageMenuAction>,
    onEmoji: (BitchatMessage, String) -> Unit,
    onMore: (BitchatMessage) -> Unit,
    modifier: Modifier,
    reactionsEnabled: Boolean,
) {
    val transition = updateTransition(state.target, label = "reactionPicker")
    val message = transition.targetState ?: transition.currentState ?: return
    val isOpen = transition.targetState != null
    val progress by transition.animateFloat(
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

    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val scrim = MaterialTheme.colorScheme.background
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .zIndex(10f)
            .onGloballyPositioned { coordinates = it }
            // Fading everything except the message's own row toward the background reads as the
            // message being lifted, without having to know the shape of each kind of message.
            .drawBehind {
                val row = state.rowBounds ?: return@drawBehind
                val origin = coordinates?.takeIf { it.isAttached }?.positionInRoot()
                    ?: return@drawBehind
                val top = (row.top - origin.y).coerceIn(0f, size.height)
                val bottom = (row.bottom - origin.y).coerceIn(top, size.height)
                val color = scrim.copy(alpha = 0.72f * progress.coerceIn(0f, 1f))
                drawRect(color, size = Size(size.width, top))
                drawRect(color, topLeft = Offset(0f, bottom), size = Size(size.width, size.height - bottom))
            }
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
        val slotWidth = minOf(MaxSlotWidth, (maxWidth - EdgeMargin * 2 - BarPadding * 2) / slotCount)
        val density = LocalDensity.current
        val safeInsets = WindowInsets.safeDrawing
        val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val alignRight = state.alignEnd != isRtl
        val origin = TransformOrigin(if (alignRight) 0.9f else 0.1f, 1f)

        Layout(
            content = {
                Box(
                    Modifier.graphicsLayer {
                        alpha = progress.coerceIn(0f, 1f)
                        scaleX = 0.7f + 0.3f * progress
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
                Box(
                    Modifier.graphicsLayer {
                        alpha = progress.coerceIn(0f, 1f)
                        scaleX = 0.85f + 0.15f * progress
                        scaleY = scaleX
                        transformOrigin = TransformOrigin(origin.pivotFractionX, 0f)
                    }
                ) {
                    MessageMenu(actions, enabled = isOpen, onDone = state::dismiss)
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) { measurables, constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val root = coordinates?.takeIf { it.isAttached }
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
                            left + BarPadding.toPx() + slot * (visual + 0.5f)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ReactionBar(
    state: ReactionPickerState,
    slotWidth: Dp,
    mine: Set<String>,
    enabled: Boolean,
    onChoose: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    // A floating pill lifted off the dimmed conversation by fill and shadow alone, no outline.
    Surface(
        shape = CircleShape,
        color = floatingSurfaceColor(),
        shadowElevation = FloatingElevation,
        modifier = Modifier.height(BarHeight),
    ) {
        // Reserves the bar's size. The emoji themselves are drawn outside the surface, which
        // would otherwise clip the one that rises out of it.
        Box(Modifier.width(slotWidth * (MessageReactionCodec.QUICK_REACTIONS.size + 1) + BarPadding * 2))
    }
    Row(
        modifier = Modifier
            .height(BarHeight)
            .padding(horizontal = BarPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MessageReactionCodec.QUICK_REACTIONS.forEachIndexed { index, emoji ->
            val description = stringResource(R.string.cd_react_with, emoji)
            ReactionSlot(state, index, slotWidth, emoji in mine, description, enabled, onChoose) {
                Text(
                    text = emoji,
                    // Sized in dp: the slots do not grow with the font scale, so neither may these.
                    fontSize = with(LocalDensity.current) { 26.dp.toSp() },
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        ReactionSlot(
            state = state,
            index = MessageReactionCodec.QUICK_REACTIONS.size,
            width = slotWidth,
            isMine = false,
            description = stringResource(R.string.cd_more_emoji),
            enabled = enabled,
            onChoose = onChoose,
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun ReactionSlot(
    state: ReactionPickerState,
    index: Int,
    width: Dp,
    isMine: Boolean,
    description: String,
    enabled: Boolean,
    onChoose: (Int) -> Unit,
    content: @Composable () -> Unit,
) {
    val isHovered = state.hovered == index
    val snap = spring<Float>(dampingRatio = 0.55f, stiffness = Spring.StiffnessMedium)
    val scale by animateFloatAsState(
        targetValue = when {
            isHovered -> 1.6f
            state.hovered >= 0 -> 0.86f
            else -> 1f
        },
        animationSpec = snap,
        label = "reactionScale",
    )
    val lift by animateDpAsState(
        targetValue = if (isHovered) HoverLift else 0.dp,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
        label = "reactionLift",
    )
    val pull by animateFloatAsState(if (isHovered) 1f else 0f, snap, label = "reactionPull")
    val highlight = MaterialTheme.colorScheme.primary

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .zIndex(if (isHovered) 1f else 0f)
            .size(width = width, height = BarHeight)
            .drawBehind {
                // Stays in the bar to mark the slot while its emoji rises above the finger.
                if (pull > 0f) {
                    drawCircle(highlight.copy(alpha = 0.28f * pull.coerceIn(0f, 1f)), radius = 18.dp.toPx() * pull)
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = { onChoose(index) },
            )
            .semantics {
                contentDescription = description
                selected = isMine
            },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationY = -lift.toPx()
                    // Lean toward the finger, as if held by it, until a neighbour takes over.
                    val center = state.slots?.centersX?.getOrNull(index)
                    if (pull > 0f && center != null) {
                        val lean = MaxLean.toPx()
                        translationX = ((state.finger.x - center) * 0.35f).coerceIn(-lean, lean) * pull
                    }
                }
                .then(
                    if (isMine) {
                        // Your current reaction sits on a soft green disc; picking it again removes it.
                        Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f), CircleShape)
                    } else {
                        Modifier
                    }
                )
                .size(minOf(width, 40.dp)),
        ) {
            content()
        }
    }
}

@Composable
private fun MessageMenu(
    actions: List<MessageMenuAction>,
    enabled: Boolean,
    onDone: () -> Unit,
) {
    if (actions.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    Surface(
        shape = RoundedCornerShape(MenuCorner),
        color = floatingSurfaceColor(),
        shadowElevation = FloatingElevation,
        modifier = Modifier.width(MenuWidth),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            actions.forEachIndexed { index, action ->
                val destructive = action.color == colors.error
                if (index > 0) {
                    val previousDestructive = actions[index - 1].color == colors.error
                    if (destructive && !previousDestructive) {
                        // Destructive actions sit in their own group, as on iOS context menus.
                        Spacer(
                            Modifier
                                .fillMaxWidth()
                                .height(MenuGroupGap)
                                .background(palette.groupedBackground.copy(alpha = 0.7f))
                        )
                    } else {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = if (action.icon != null) MenuDividerInset else 16.dp),
                            thickness = 0.5.dp,
                            color = palette.cardDivider,
                        )
                    }
                }
                MenuRow(action = action, enabled = enabled, onDone = onDone)
            }
        }
    }
}

@Composable
private fun MenuRow(
    action: MessageMenuAction,
    enabled: Boolean,
    onDone: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MenuRowHeight)
            .clickable(enabled = enabled, role = Role.Button) {
                onDone()
                action.onClick()
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        action.icon?.let { icon ->
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = action.color,
                modifier = Modifier.size(MenuIconSize),
            )
            Spacer(Modifier.width(MenuIconGap))
        }
        Text(
            text = action.title,
            style = MaterialTheme.typography.bodyLarge,
            color = action.color,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Fill of the floating bar and menu. Dark: one step above the cards, so it reads as lifted over
 * the dimmed chat. Light: the white card colour, carried by its shadow.
 */
@Composable
private fun floatingSurfaceColor(): Color {
    val colors = MaterialTheme.colorScheme
    return if (colors.background.luminance() < 0.5f) colors.surfaceContainerHigh else LocalBitchatPalette.current.card
}

internal const val REACTION_PICKER_TAG = "reaction-picker"
