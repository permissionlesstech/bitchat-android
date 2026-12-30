package com.bitchat.android.ui.walkie

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.features.walkie.WalkieTalkieRules
import com.bitchat.android.features.walkie.WalkieTransmitter
import com.bitchat.android.onboarding.PermissionRequester

/** The talk key wired to the tuned channel: it opens the microphone, arms cancel, and lets go. */
@Composable
internal fun WalkieHoldKey(
    hold: WalkieHoldState,
    transmitter: WalkieTransmitter,
    isOnAir: () -> Boolean,
    tape: WalkieTape,
    micPermission: PermissionRequester,
    mode: KeyMode,
    accent: Color,
    readouts: Pair<KeyReadout, KeyReadout>,
    haptics: WalkieHaptics,
    colors: WalkieDeckColors,
    modifier: Modifier = Modifier
) {
    val holdLabel = stringResource(R.string.walkie_hold_to_talk)
    val locale = LocalConfiguration.current.locales[0]
    WalkieKey(
        mode = mode,
        accent = accent,
        level = transmitter.micLevel,
        progress = { WalkieTalkieRules.progress(hold.elapsedMs) },
        start = readouts.first,
        end = readouts.second,
        hint = holdLabel.uppercase(locale),
        sentPulse = { hold.sentPulse.value },
        shakeOffset = { hold.shake.value },
        colors = colors,
        haptics = haptics,
        a11yLabel = holdLabel,
        a11yOnAir = stringResource(R.string.walkie_on_air),
        a11yTalk = stringResource(R.string.walkie_a11y_talk),
        a11ySend = stringResource(R.string.walkie_a11y_send),
        onPress = {
            if (!micPermission.isGranted) {
                micPermission.request()
                false
            } else {
                hold.outcome = null
                transmitter.press()
            }
        },
        onCancelArmedChange = { armed ->
            hold.cancelArmed = armed
            haptics.perform(if (armed) WalkieHaptic.CANCEL_ARMED else WalkieHaptic.CANCEL_DISARMED)
        },
        onRelease = { cancel ->
            // Grey the take out the moment it is let go, before the recorder has even stopped.
            if (cancel && isOnAir()) tape.currentTake?.let(tape::discardTake)
            transmitter.release(cancel)
        },
        modifier = modifier
    )
}
