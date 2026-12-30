package com.bitchat.watch.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ripple
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Native Wear bottom action bar (designed for the ScreenScaffold `edgeButton` slot): a keyboard
 * button that opens the text input screen, and a mic button — hold it to record and release to
 * send, or tap it to open the recording view and start from there. Recording state lives in
 * [VoiceNoteController], hoisted at screen level so [VoiceRecordOverlay] can render full-screen
 * outside this slot.
 */
@Composable
fun ChatActionBar(
    onKeyboard: () -> Unit,
    voice: VoiceNoteController,
    busyTalker: String? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) voice.open() } // The finger that asked is long gone.
    fun canRecord() = ContextCompat.checkSelfPermission(
        context, Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

    // Someone else holding the public channel tints the mic amber; recording fills it red.
    val micContainer by animateColorAsState(
        targetValue = when {
            voice.recording -> MaterialTheme.colorScheme.error
            busyTalker != null -> palette.accentOrange.copy(alpha = 0.28f)
            else -> palette.card
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "micContainer"
    )
    val micTint by animateColorAsState(
        targetValue = when {
            voice.recording -> MaterialTheme.colorScheme.onError
            busyTalker != null -> palette.accentOrange
            else -> MaterialTheme.colorScheme.primary
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "micTint"
    )
    var micPressed by remember { mutableStateOf(false) }

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RoundActionButton(onClick = onKeyboard, container = palette.card) {
            Icon(
                imageVector = PaperIcons.Keyboard,
                contentDescription = "Type message",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(ActionIconSize)
            )
        }
        Box(
            modifier = Modifier
                .size(ActionButtonSize)
                .pressScale(micPressed)
                .clip(CircleShape)
                .background(micContainer)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    // Screen readers cannot hold.
                    onClick {
                        if (canRecord()) voice.open()
                        else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        true
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            micPressed = true
                            if (canRecord()) {
                                voice.press()
                            } else {
                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                            // Only a clean release stops here. If the scroll parent steals
                            // the pointer mid-drag (cancel), keep recording — the
                            // screen-level release watcher in ChatScaffold stops when the
                            // finger actually lifts, anywhere on the screen.
                            val released = tryAwaitRelease()
                            micPressed = false
                            if (released) {
                                voice.release(isTap = true)
                            }
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = PaperIcons.Mic,
                contentDescription = "Record voice message",
                tint = micTint,
                modifier = Modifier.size(ActionIconSize)
            )
        }
    }
}

internal val ActionButtonSize = 48.dp
internal val ActionIconSize = 22.dp

/** Round 48dp action in the chat's visual language, with a soft press-down. */
@Composable
internal fun RoundActionButton(
    onClick: () -> Unit,
    container: Color,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .size(ActionButtonSize)
            .pressScale(pressed)
            .clip(CircleShape)
            .background(container)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/** Buttons sink slightly under the finger and spring back on release. */
@Composable
internal fun Modifier.pressScale(pressed: Boolean): Modifier {
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.9f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
        label = "pressScale"
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
