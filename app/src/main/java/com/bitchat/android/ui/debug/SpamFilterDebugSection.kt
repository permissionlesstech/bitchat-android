package com.bitchat.android.ui.debug

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperSwitch
import com.bitchat.android.spam.SpamFilter
import com.bitchat.android.spam.SpamFilterPreferences
import com.bitchat.android.spam.SpamTuning
import kotlin.math.roundToInt

/** Debug controls for the spam filter: live limit tuning and the mark-instead-of-hide bypass. */
@Composable
fun SpamFilterDebugSection() {
    val filterEnabled by SpamFilterPreferences.enabled.collectAsState()
    val bypass by SpamFilterPreferences.debugBypass.collectAsState()
    val tuning by SpamFilterPreferences.tuning.collectAsState()
    val flagged by SpamFilter.shared.flagged.collectAsState()
    val update: (SpamTuning) -> Unit = SpamFilterPreferences::setTuning

    DebugCard(
        title = "Spam filter",
        icon = Icons.Filled.FilterAlt,
        trailing = {
            PaperSwitch(checked = filterEnabled, onCheckedChange = SpamFilterPreferences::setEnabled)
        }
    ) {
        DebugToggleLine(
            label = "Show spam in red instead of hiding it",
            subtitle = "Bypass for debugging. ${flagged.size} marked since the last reset or limit change.",
            checked = bypass,
            onCheckedChange = SpamFilterPreferences::setDebugBypass,
            enabled = filterEnabled
        )

        PaperDivider()

        DebugHint("Limits per sender. Changing one starts every sender with a full budget.")
        TuningSlider("Message burst", "${tuning.messageBurst} messages", tuning.messageBurst, 1..30) {
            update(tuning.copy(messageBurst = it))
        }
        TuningSlider("Message refill", "1 every ${tuning.secondsPerMessage} s", tuning.secondsPerMessage, 1..60) {
            update(tuning.copy(secondsPerMessage = it))
        }
        TuningSlider("Characters", "${tuning.charactersPerMinute} per minute", tuning.charactersPerMinute, 100..3000, step = 50) {
            update(tuning.copy(charactersPerMinute = it))
        }
        TuningSlider("Links", "${tuning.linksPerMinute} per minute", tuning.linksPerMinute, 0..10) {
            update(tuning.copy(linksPerMinute = it))
        }
        TuningSlider("Repeats allowed", "${tuning.allowedRepeats} near-copies", tuning.allowedRepeats, 0..10) {
            update(tuning.copy(allowedRepeats = it))
        }
        TuningSlider("Copies from other users allowed", "${tuning.crossUserAllowedRepeats} near-copies", tuning.crossUserAllowedRepeats, 0..10) {
            update(tuning.copy(crossUserAllowedRepeats = it))
        }
        TuningSlider("Compare across users from", "${tuning.crossUserMinLength} chars", tuning.crossUserMinLength, 4..100) {
            update(tuning.copy(crossUserMinLength = it))
        }
        TuningSlider("Near-copy match", "≥ ${tuning.repeatSimilarityPercent}%", tuning.repeatSimilarityPercent, 50..100) {
            update(tuning.copy(repeatSimilarityPercent = it))
        }
        TuningSlider("Repeat window", "${tuning.repeatWindowMinutes} min", tuning.repeatWindowMinutes, 1..60) {
            update(tuning.copy(repeatWindowMinutes = it))
        }
        TuningSlider("Repeated characters", "≥ ${tuning.selfMatchPercent}% self-match", tuning.selfMatchPercent, 50..100) {
            update(tuning.copy(selfMatchPercent = it))
        }
        TuningSlider("Repeated characters from", "${tuning.selfMatchMinLength} chars", tuning.selfMatchMinLength, 8..200, step = 4) {
            update(tuning.copy(selfMatchMinLength = it))
        }

        Row {
            Spacer(Modifier.weight(1f))
            PaperButton(
                text = "Reset to defaults",
                onClick = { update(SpamTuning.DEFAULT) },
                enabled = tuning != SpamTuning.DEFAULT,
                style = PaperButtonStyle.Tonal,
                compact = true
            )
        }
    }
}

@Composable
private fun TuningSlider(
    label: String,
    valueText: String,
    value: Int,
    range: IntRange,
    step: Int = 1,
    onChange: (Int) -> Unit
) {
    DebugSliderLine(
        label = label,
        valueText = valueText,
        value = value.toFloat(),
        onValueChange = { raw ->
            val snapped = range.first + ((raw - range.first) / step).roundToInt() * step
            onChange(snapped.coerceIn(range))
        },
        valueRange = range.first.toFloat()..range.last.toFloat(),
        steps = ((range.last - range.first) / step - 1).coerceAtLeast(0)
    )
}
