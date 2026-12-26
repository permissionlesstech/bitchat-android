package com.bitchat.android.core.ui.component.paper

import com.bitchat.android.ui.theme.BitchatMotion
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.rememberPressScale
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette

/*
 * Soft Paper surfaces, shapes, spacing, and elevation primitives.
 *
 * Principles, in order:
 *  1. Two tones. Paper behind, cards (or ink) in front. A screen should read in grey-scale first.
 *  2. Colour is information. Peer identity, the green "it worked" accent and the warm red of a
 *     failure are the only hues; decoration never gets one.
 *  3. Metadata whispers. Times, states and IDs are small uppercase mono labels *outside* the thing
 *     they describe, never inside the reading line.
 *  4. Soft depth. Cards lift with a diffuse shadow by day and a hairline by night; nothing has a
 *     hard border or a heavy fill.
 *  5. Big, calm targets. Primary actions are 48dp ink pills; icon buttons are 40dp paper circles
 *     centered in 48dp touch targets.
 */

/** Shapes shared by every Soft Paper surface. */
object PaperShapes {
    val Card = RoundedCornerShape(22.dp)
    val CardSmall = RoundedCornerShape(16.dp)
    val Well = RoundedCornerShape(12.dp)
    val Chip = RoundedCornerShape(50)
    val Pill = RoundedCornerShape(50)
    val Sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
}

/** Spacing rhythm. Screens use these instead of ad-hoc numbers. */
object PaperSpacing {
    /** Outer margin of a screen or sheet. */
    val Screen: Dp = 16.dp
    /** Gap between stacked cards or groups. */
    val Group: Dp = 20.dp
    /** Inner padding of a card. */
    val Card: Dp = 16.dp
    /** Gap between a section label and its card. */
    val Label: Dp = 8.dp
}

/** How far a surface lifts off the paper. */
enum class PaperElevation(internal val shadow: Dp) {
    /** Sits flat; separated by colour alone. */
    Flat(0.dp),
    /** Cards, bubbles, grouped rows. */
    Raised(6.dp),
    /** Floating controls: the composer, icon buttons, the scroll-to-bottom pill. */
    Floating(12.dp),
}

/**
 * The single way to put a Soft Paper surface on screen: a diffuse tinted shadow by day, a
 * hairline outline by night (shadows vanish on charcoal), then the fill.
 */
fun Modifier.paperSurface(
    palette: PaperPalette,
    shape: Shape = PaperShapes.Card,
    color: Color = palette.card,
    elevation: PaperElevation = PaperElevation.Raised,
): Modifier {
    val lifted = when {
        elevation == PaperElevation.Flat -> this
        else -> {
            val shadowed = if (!palette.isDark) {
                this.shadow(
                    elevation = elevation.shadow,
                    shape = shape,
                    clip = false,
                    ambientColor = palette.shadow.copy(alpha = 0.05f),
                    spotColor = palette.shadow.copy(alpha = 0.12f),
                )
            } else {
                this
            }
            if (palette.useCardHairline) {
                shadowed.border(1.dp, palette.hairline, shape)
            } else {
                shadowed
            }
        }
    }
    return lifted.background(color, shape).clip(shape)
}

/** [paperSurface] reading the palette from the theme. */
@Composable
fun Modifier.paperCard(
    shape: Shape = PaperShapes.Card,
    color: Color? = null,
    elevation: PaperElevation = PaperElevation.Raised,
): Modifier {
    val palette = LocalPaperPalette.current
    return paperSurface(palette, shape, color ?: palette.card, elevation)
}

/** A white (or lifted charcoal) card on the paper. */
@Composable
fun PaperCard(
    modifier: Modifier = Modifier,
    shape: Shape = PaperShapes.Card,
    color: Color? = null,
    elevation: PaperElevation = PaperElevation.Raised,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val cardModifier = if (onClick != null) {
        val interaction = remember { MutableInteractionSource() }
        val scale = rememberPressScale(interaction, pressedScale = 0.985f)
        modifier
            .scale(scale)
            .paperCard(shape, color, elevation)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
            )
    } else {
        modifier.paperCard(shape, color, elevation)
    }
    Column(
        modifier = cardModifier.padding(contentPadding),
        content = content,
    )
}

/**
 * One row-sized slice of a card made of several lazy-list items, so rows can still animate on
 * their own while reading as a single card.
 *
 * The soft shadow (day) or hairline (night) is drawn from a card shape stretched past the slice's
 * inner seams and then clipped back to the slice, so the edge runs unbroken from one slice to the
 * next with rounded corners only at the very top and bottom.
 */
@Composable
fun PaperCardSlice(
    isFirst: Boolean,
    isLast: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val palette = LocalPaperPalette.current
    val corner = 22.dp
    // Eased, so that the corners of a row that becomes the first or last one round off.
    val seamOverhangTop by animateDpAsState(if (isFirst) 0.dp else corner * 2, SeamSpec, "sliceTop")
    val seamOverhangBottom by animateDpAsState(if (isLast) 0.dp else corner * 2, SeamSpec, "sliceBottom")
    val sliceShape = remember(seamOverhangTop, seamOverhangBottom) {
        StretchedCardShape(corner, seamOverhangTop, seamOverhangBottom)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PaperSpacing.Screen)
            .drawWithContent {
                val bleed = PaperSpacing.Screen.toPx()
                fun edge(overhang: Dp) = bleed * (1f - overhang / (corner * 2))
                clipRect(
                    left = -bleed,
                    top = -edge(seamOverhangTop),
                    right = size.width + bleed,
                    bottom = size.height + edge(seamOverhangBottom),
                ) {
                    this@drawWithContent.drawContent()
                }
            },
    ) {
        if (!palette.isDark) {
            Box(
                Modifier
                    .matchParentSize()
                    .overhang(seamOverhangTop, seamOverhangBottom)
                    .shadow(
                        elevation = PaperElevation.Raised.shadow,
                        shape = PaperShapes.Card,
                        clip = false,
                        ambientColor = palette.shadow.copy(alpha = 0.05f),
                        spotColor = palette.shadow.copy(alpha = 0.12f),
                    ),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(sliceShape)
                .background(palette.card),
        ) {
            content()
        }
        if (palette.useCardHairline) {
            Box(
                Modifier
                    .matchParentSize()
                    .overhang(seamOverhangTop, seamOverhangBottom)
                    .border(1.dp, palette.hairline, PaperShapes.Card),
            )
        }
    }
}

private val SeamSpec = tween<Dp>(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)

/** The card a slice is cut from: its rounded ends lie [top] above and [bottom] below the slice. */
private data class StretchedCardShape(val corner: Dp, val top: Dp, val bottom: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        with(density) {
            Outline.Rounded(
                RoundRect(
                    left = 0f,
                    top = -top.toPx(),
                    right = size.width,
                    bottom = size.height + bottom.toPx(),
                    cornerRadius = CornerRadius(corner.toPx()),
                )
            )
        }
}

private fun Modifier.overhang(top: Dp, bottom: Dp): Modifier = layout { measurable, constraints ->
    val topPx = top.roundToPx()
    val bottomPx = bottom.roundToPx()
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val placeable = measurable.measure(
        Constraints.fixed(width, height + topPx + bottomPx),
    )
    layout(width, height) { placeable.place(0, -topPx) }
}

/** A sunken callout well for practical tips, notes, and permission rationales. */
@Composable
fun PaperCallout(
    body: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    title: String? = null,
    iconTint: Color = LocalPaperPalette.current.inkMuted,
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.sunken, PaperShapes.CardSmall)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = if (title != null) Alignment.Top else Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(if (title != null) 20.dp else 18.dp),
        )
        if (title != null) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text = title, style = MaterialTheme.typography.titleSmall, color = palette.ink)
                Text(text = body, style = MaterialTheme.typography.bodySmall, color = palette.inkMuted)
            }
        } else {
            Text(text = body, style = MaterialTheme.typography.bodyMedium, color = palette.ink)
        }
    }
}

/** Provides ink as the content colour, for icons placed directly on paper. */
@Composable
fun ProvideInk(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalContentColor provides LocalPaperPalette.current.ink, content = content)
}

/**
 * Runs [action] when this is held, for something a tap does nothing on. A clickable would tell
 * screen readers to double-tap it all the same.
 *
 * It knocks as it fires, like `combinedClickable` does for its own long click, so a caller must not
 * add a second haptic.
 */
@Composable
internal fun Modifier.onHold(action: () -> Unit): Modifier {
    val currentAction by rememberUpdatedState(action)
    val haptic = LocalHapticFeedback.current
    return this
        .pointerInput(haptic) {
            detectTapGestures(
                onLongPress = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    currentAction()
                }
            )
        }
        // One stop for a screen reader, with everything inside it, as with a clickable.
        .semantics(mergeDescendants = true) {
            onLongClick {
                currentAction()
                true
            }
        }
}

/**
 * Like [onHold], but also where a child takes taps of its own, such as a link: holding runs
 * [action], and letting go then does not count as a tap on the child.
 */
@Composable
internal fun Modifier.onHoldAnywhere(label: String, action: () -> Unit): Modifier {
    val currentAction by rememberUpdatedState(action)
    val haptic = LocalHapticFeedback.current
    return this
        .pointerInput(haptic) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val isHeld = try {
                    withTimeout(viewConfiguration.longPressTimeoutMillis) {
                        // Null as well when a scroll takes over.
                        waitForUpOrCancellation(PointerEventPass.Initial)
                    }
                    false
                } catch (_: PointerEventTimeoutCancellationException) {
                    true
                }
                if (!isHeld) return@awaitEachGesture
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                currentAction()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
        .semantics(mergeDescendants = true) {
            onLongClick(label) {
                currentAction()
                true
            }
        }
}
