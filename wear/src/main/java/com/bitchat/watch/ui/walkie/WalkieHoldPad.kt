package com.bitchat.watch.ui.walkie

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.core.content.ContextCompat
import com.bitchat.android.features.walkie.WalkieOutcome
import com.bitchat.android.features.walkie.WalkieTarget
import com.bitchat.android.features.walkie.WalkieTransmitter
import com.bitchat.watch.groups.WearGroupRuntime
import com.bitchat.watch.ui.WearHaptics

/** The pad wired to the radio: a hold opens the microphone, letting go sends or cancels. */
@Composable
internal fun WalkieHoldPad(
    target: WalkieTarget,
    active: Boolean,
    mode: WalkieMode,
    accent: Color,
    diameter: Dp,
    transmitter: WalkieTransmitter,
    hold: WalkieHoldState,
    microphoneAllowed: () -> Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val runtime = remember(context) { WearGroupRuntime.getInstance(context) }
    WalkiePad(
        active = active,
        mode = mode,
        accent = accent,
        diameter = diameter,
        showSentGlyph = hold.outcome == WalkieOutcome.SENT || hold.outcome == WalkieOutcome.SENT_AT_LIMIT,
        shakeOffset = { hold.shake.value },
        onPress = {
            if (!active || !microphoneAllowed()) {
                false
            } else if (target is WalkieTarget.Group && !canTalkToGroup(context, runtime, target)) {
                // Without internet there is no voice note to fall back on.
                WearHaptics.reject(context)
                runtime.prepareLiveVoice(target.conversationID)
                false
            } else {
                hold.cancelArmed = false
                hold.outcome = null
                // Not when it ended: the time ring and the clock are still fading out then.
                transmitter.press().also { hasStarted -> if (hasStarted) hold.elapsedMs = 0L }
            }
        },
        onCancelArmedChange = { armed ->
            if (canArmWalkieCancel(transmitter.state.value)) {
                hold.cancelArmed = armed
                WearHaptics.tick(context)
            }
        },
        onRelease = { cancel ->
            hold.cancelArmed = false
            transmitter.release(cancel)
        },
        modifier = modifier,
    )
}

/** Whether the microphone may be used; asks for it when it may not. */
@Composable
internal fun rememberMicrophonePermission(): () -> Boolean {
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* The next hold starts talking; a hold cannot survive a permission dialog. */ }
    return {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        granted
    }
}
