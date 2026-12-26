package com.bitchat.android.ui.crew

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.sosHoldFill
import kotlinx.coroutines.launch

internal const val SOS_HOLD_MS = 1_500

/** Sends SOS once held long enough. It fills up meanwhile, and empties when let go too early. */
@Composable
internal fun SosButton(onHeld: () -> Unit, onAccessibilityClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val fill = remember { Animatable(0f) }
    val currentOnHeld by rememberUpdatedState(onHeld)
    val label = stringResource(R.string.crew_sos_hold)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clip(PaperShapes.Pill)
            .background(palette.accentRed)
            .drawBehind {
                val width = size.width * fill.value
                val left = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
                drawRect(
                    color = palette.sosHoldFill,
                    topLeft = Offset(left, 0f),
                    size = Size(width, size.height)
                )
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val hold = scope.launch {
                            // Timed by the frame clock. An animation would follow the system's
                            // animation speed, and with animations off a touch would send SOS.
                            val start = withFrameMillis { it }
                            var held = 0L
                            while (held < SOS_HOLD_MS) {
                                fill.snapTo(held / SOS_HOLD_MS.toFloat())
                                held = withFrameMillis { it - start }
                            }
                            fill.snapTo(1f)
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            currentOnHeld()
                        }
                        try {
                            tryAwaitRelease()
                        } finally {
                            hold.cancel()
                            scope.launch { fill.animateTo(0f, tween(BitchatMotion.STANDARD_MS)) }
                        }
                    }
                )
            }
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                onClick { onAccessibilityClick(); true }
            }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
    ) {
        Icon(
            crewStatusIcon(CrewCheckInStatus.SOS),
            contentDescription = null,
            tint = palette.onAccentRed,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = palette.onAccentRed
        )
    }
}
