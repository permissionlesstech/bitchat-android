package com.bitchat.watch.ui.crew

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.sosHoldFill
import com.bitchat.watch.ui.WearHaptics
import com.bitchat.watch.ui.chat.pressScale
import com.bitchat.watch.ui.theme.ChatVisualTokens
import com.bitchat.watch.ui.wearTween
import kotlinx.coroutines.launch

/** Two check-ins side by side, each half as wide as the display allows here. */
@Composable
internal fun CheckInPair(
    first: CrewCheckInStatus,
    second: CrewCheckInStatus,
    current: CrewCheckInStatus?,
    onCheckIn: (CrewCheckInStatus) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(first, second).forEach { status ->
            CheckInButton(status, status == current, { onCheckIn(status) }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun CheckInButton(
    status: CrewCheckInStatus,
    isCurrent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val interactions = remember { MutableInteractionSource() }
    val isPressed by interactions.collectIsPressedAsState()
    val accent = if (status.isUrgent) palette.accentRed else palette.accentGreen
    val tint by animateColorAsState(
        when {
            isCurrent || status.isUrgent -> accent
            else -> palette.ink
        },
        wearTween(BitchatMotion.STANDARD_MS),
        label = "checkInTint"
    )
    val outline by animateColorAsState(
        accent.copy(alpha = if (isCurrent) 0.8f else 0f),
        wearTween(BitchatMotion.STANDARD_MS),
        label = "checkInOutline"
    )
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = modifier
            .heightIn(min = 56.dp)
            .pressScale(isPressed)
            .clip(shape)
            .background(palette.card)
            .border(1.5.dp, outline, shape)
            .clickable(interactions, indication = null, role = Role.Button, onClick = onClick)
            .semantics { selected = isCurrent }
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
    ) {
        Icon(status.icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Text(text = status.label, style = ChatVisualTokens.SystemActionStyle, color = palette.ink, maxLines = 1)
    }
}

internal const val SOS_HOLD_MS = 1_500

/**
 * Sends SOS once held long enough. It fills up meanwhile, with a tick for each third of the way,
 * and empties when let go too early.
 */
@Composable
internal fun SosButton(onHeld: () -> Unit, onAccessibilityClick: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fill = remember { Animatable(0f) }
    var isPressed by remember { mutableStateOf(false) }
    val currentOnHeld by rememberUpdatedState(onHeld)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .pressScale(isPressed)
            .clip(CircleShape)
            .background(palette.accentRed)
            .drawBehind {
                drawRect(palette.sosHoldFill, size = Size(size.width * fill.value, size.height))
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        WearHaptics.tick(context)
                        val hold = scope.launch {
                            // Timed by the frame clock. An animation would follow the system's
                            // animation speed, and with animations off a touch would send SOS.
                            val start = withFrameMillis { it }
                            var held = 0L
                            var ticks = 0L
                            while (held < SOS_HOLD_MS) {
                                fill.snapTo(held / SOS_HOLD_MS.toFloat())
                                if (held * SOS_TICKS / SOS_HOLD_MS > ticks) {
                                    ticks++
                                    WearHaptics.tick(context)
                                }
                                held = withFrameMillis { it - start }
                            }
                            fill.snapTo(1f)
                            WearHaptics.knock(context)
                            currentOnHeld()
                        }
                        try {
                            tryAwaitRelease()
                        } finally {
                            isPressed = false
                            hold.cancel()
                            scope.launch { fill.animateTo(0f, tween(BitchatMotion.STANDARD_MS)) }
                        }
                    }
                )
            }
            .clearAndSetSemantics {
                contentDescription = "Hold for SOS"
                role = Role.Button
                // Screen readers cannot hold.
                onClick { onAccessibilityClick(); true }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
    ) {
        Icon(
            CrewCheckInStatus.SOS.icon,
            contentDescription = null,
            tint = palette.onAccentRed,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = "Hold for SOS",
            style = ChatVisualTokens.RowTitleStyle.copy(fontSize = 15.sp),
            color = palette.onAccentRed,
            maxLines = 1
        )
    }
}

private const val SOS_TICKS = 3
