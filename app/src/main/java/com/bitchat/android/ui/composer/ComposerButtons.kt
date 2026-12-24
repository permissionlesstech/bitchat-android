package com.bitchat.android.ui.composer

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.bitchat.android.R
import com.bitchat.android.core.ui.ComposerButtonDisc
import com.bitchat.android.core.ui.ComposerButtonSize
import com.bitchat.android.core.ui.ComposerIconSize
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.animatePaperColorAsState

/**
 * The shared visual treatment for every button in the composer: attach, microphone, send.
 *
 * Soft Paper: at rest a button is a bare ink glyph on the white pill; "active" (send with
 * something to send, microphone while recording) fills into a solid disc — ink by default, the
 * caller's accent otherwise — with the glyph knocked out in paper. One clear primary action at a
 * time, the rest quiet.
 *
 * The caller owns the gesture, because the buttons need different ones (a click, or
 * press-and-hold for the microphone). This composable only supplies
 * the geometry, the colours, and the press feedback.
 */
@Composable
internal fun ComposerActionSurface(
    isActive: Boolean,
    modifier: Modifier = Modifier,
    isPressed: Boolean = false,
    /** Fill for the active state. Defaults to ink. */
    activeColor: Color = Color.Unspecified,
    contentDescription: String? = null,
    content: @Composable (tint: Color) -> Unit
) {
    val palette = LocalPaperPalette.current
    val accent = if (activeColor == Color.Unspecified) palette.action else activeColor

    val container by animatePaperColorAsState(
        targetValue = if (isActive) accent else accent.copy(alpha = 0f),
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "composerButtonContainer"
    )
    val activeTint = when (activeColor) {
        palette.accentRed -> palette.onAccentRed
        palette.accentOrange -> palette.onAccentOrange
        else -> palette.onAction
    }
    val tint by animatePaperColorAsState(
        targetValue = if (isActive) activeTint else palette.inkMuted,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "composerButtonTint"
    )
    // A small dip on press. Spring rather than tween so the release overshoots very slightly and
    // the button feels physical instead of merely animated.
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.88f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessHigh
        ),
        label = "composerButtonScale"
    )

    Box(
        modifier = modifier.size(ComposerButtonSize),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(ComposerButtonDisc)
                .scale(scale)
                .background(container, CircleShape)
                .semantics { contentDescription?.let { this.contentDescription = it } },
            contentAlignment = Alignment.Center
        ) {
            content(tint)
        }
    }
}

/**
 * Opens the tray with everything that can be attached, or the camera at once when held. The plus
 * turns into a cross while either is open.
 */
@Composable
internal fun AttachButton(
    isOpen: Boolean,
    enabled: Boolean,
    onOpenTray: () -> Unit,
    onOpenCamera: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val turn by animateFloatAsState(
        targetValue = if (isOpen) 45f else 0f,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "attachTurn"
    )
    ComposerActionSurface(
        isActive = false,
        isPressed = isPressed,
        modifier = modifier.combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onLongClickLabel = stringResource(R.string.attach_camera),
            onLongClick = onOpenCamera,
            onClick = onOpenTray
        )
    ) { tint ->
        Icon(
            imageVector = PaperIcons.Plus,
            contentDescription = stringResource(R.string.cd_attach),
            tint = tint,
            modifier = Modifier.size(ComposerIconSize).rotate(turn)
        )
    }
}

/**
 * Send affordance. Only rendered when there is something to send, so its mere presence is the
 * signal; it does not need to shout in the terminal's full-brightness green as well.
 */
@Composable
internal fun SendButton(
    isAccented: Boolean,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val palette = LocalPaperPalette.current
    val colorScheme = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    ComposerActionSurface(
        isActive = enabled,
        isPressed = isPressed,
        // Private chats and channels keep their orange identity, disc and glyph together.
        activeColor = if (isAccented) palette.accentOrange else palette.action,
        modifier = modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled
        ) { onSend() }
    ) { tint ->
        Icon(
            imageVector = PaperIcons.ArrowUp,
            contentDescription = stringResource(id = R.string.send_message),
            modifier = Modifier.size(ComposerIconSize),
            tint = tint
        )
    }
}

/**
 * How far a message in `#mesh` travels while the mesh bridge is on: the bridge's glyph while it also
 * goes over the internet, a radio tower while it stays in radio range. An icon alone cannot explain
 * that, so a tap names both choices instead of switching at once.
 */
@Composable
internal fun BridgeScopeButton(
    nearbyOnly: Boolean,
    onNearbyOnlyChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    var isMenuOpen by remember { mutableStateOf(false) }
    Box(modifier) {
        ComposerActionSurface(
            isActive = !nearbyOnly,
            isPressed = isPressed,
            activeColor = palette.accentPurple,
            contentDescription = stringResource(
                if (nearbyOnly) R.string.cd_bridge_scope_nearby_only else R.string.cd_bridge_scope_bridged
            ),
            modifier = Modifier.clickable(
                interactionSource = interactionSource,
                // The disc dips under the finger, like every other button in the composer.
                indication = null,
                role = Role.Button
            ) { isMenuOpen = true }
        ) { tint ->
            PaperSwap(nearbyOnly) { shown ->
                Icon(
                    imageVector = if (shown) PaperIcons.RadioTower else PaperIcons.Mesh,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(ComposerIconSize)
                )
            }
        }
        PaperDropdownMenu(
            expanded = isMenuOpen,
            onDismissRequest = { isMenuOpen = false },
            actions = listOf(
                PaperMenuAction(
                    title = stringResource(R.string.about_mesh_bridge_title),
                    description = stringResource(R.string.bridge_scope_bridged_hint),
                    icon = PaperIcons.Mesh,
                    isSelected = !nearbyOnly,
                    onClick = { onNearbyOnlyChange(false) }
                ),
                PaperMenuAction(
                    title = stringResource(R.string.bridge_scope_nearby_only),
                    icon = PaperIcons.RadioTower,
                    isSelected = nearbyOnly,
                    onClick = { onNearbyOnlyChange(true) }
                )
            )
        )
    }
}
