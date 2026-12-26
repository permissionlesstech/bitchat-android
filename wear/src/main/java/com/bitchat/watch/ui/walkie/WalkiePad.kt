package com.bitchat.watch.ui.walkie

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import com.bitchat.android.features.walkie.WalkieTalkieRules
import com.bitchat.android.ui.theme.BitchatMotion

/** The talk pad: a tinted disc whose touch target is the disc itself. */
@Composable
internal fun WalkiePad(
    active: Boolean,
    mode: WalkieMode,
    accent: Color,
    diameter: androidx.compose.ui.unit.Dp,
    showSentGlyph: Boolean,
    shakeOffset: () -> Float,
    onPress: () -> Boolean,
    onCancelArmedChange: (Boolean) -> Unit,
    onRelease: (cancel: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val animatedAccent by animateColorAsState(accent, tween(BitchatMotion.STANDARD_MS), label = "walkiePadAccent")
    val transmitting = mode == WalkieMode.ON_AIR || mode == WalkieMode.CANCEL_ARMED || mode == WalkieMode.SENDING
    val padScale by animateFloatAsState(
        targetValue = when (mode) {
            WalkieMode.ON_AIR -> 1.06f
            WalkieMode.CANCEL_ARMED -> 0.92f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "walkiePadScale",
    )
    val fillAlpha by animateFloatAsState(
        targetValue = when (mode) {
            WalkieMode.IDLE -> 0.14f
            WalkieMode.RECEIVING -> 0.22f
            WalkieMode.SENDING -> 0.2f
            else -> 0.32f
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "walkiePadFill",
    )
    val latestActive = rememberUpdatedState(active)
    val latestOnPress = rememberUpdatedState(onPress)
    val latestOnArmed = rememberUpdatedState(onCancelArmedChange)
    val latestOnRelease = rememberUpdatedState(onRelease)

    Box(
        modifier = modifier
            .offset { IntOffset(shakeOffset().dp.roundToPx(), 0) }
            .size(diameter)
            .scale(padScale)
            .clip(CircleShape)
            .background(animatedAccent.copy(alpha = fillAlpha))
            .semantics {
                role = Role.Button
                contentDescription = "Hold to talk"
                if (transmitting) stateDescription = "On air"
                if (active) {
                    // Screen readers cannot hold: a double-tap starts, the next one sends.
                    onClick(label = if (transmitting) "Send" else "Start talking") {
                        if (transmitting) latestOnRelease.value(false) else latestOnPress.value()
                        true
                    }
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!latestActive.value) return@awaitEachGesture
                    down.consume()
                    val started = latestOnPress.value()
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = size.width / 2f
                    var armed = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        // Swallow the whole hold so the pager or swipe-back never moves under it.
                        change.consume()
                        if (!change.pressed) break
                        if (!started) continue
                        val nowArmed = WalkieTalkieRules.isCancelGesture((change.position - center).getDistance(), radius)
                        if (nowArmed != armed) {
                            armed = nowArmed
                            latestOnArmed.value(armed)
                        }
                    }
                    if (started) latestOnRelease.value(armed)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val glyph: ImageVector = when {
            showSentGlyph && mode == WalkieMode.IDLE -> Icons.Filled.Check
            mode == WalkieMode.CANCEL_ARMED -> Icons.Filled.Close
            mode == WalkieMode.RECEIVING -> Icons.AutoMirrored.Filled.VolumeUp
            else -> Icons.Filled.Mic
        }
        AnimatedContent(
            targetState = glyph,
            transitionSpec = {
                (scaleIn(spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium), initialScale = 0.6f) +
                    fadeIn(tween(BitchatMotion.STANDARD_MS))) togetherWith
                    (scaleOut(tween(BitchatMotion.QUICK_MS), targetScale = 0.6f) + fadeOut(tween(BitchatMotion.QUICK_MS)))
            },
            label = "walkieGlyph",
        ) { icon ->
            Icon(
                imageVector = icon,
                contentDescription = null,
                // Red on a red pad reads poorly on a small screen; the cancel mark goes light.
                tint = if (icon == Icons.Filled.Close) MaterialTheme.colorScheme.onSurface else animatedAccent,
                modifier = Modifier.size(diameter * 0.34f),
            )
        }
    }
}
