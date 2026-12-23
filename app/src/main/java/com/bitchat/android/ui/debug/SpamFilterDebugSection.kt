package com.bitchat.android.ui.debug

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperToggleRow
import com.bitchat.android.spam.SpamFilter
import com.bitchat.android.spam.SpamFilterPreferences
import com.bitchat.android.spam.SpamTuning

/** The spam filter switch and the mark-instead-of-hide bypass. */
@Composable
internal fun SpamFilterDebugSection() {
    val filterEnabled by SpamFilterPreferences.enabled.collectAsStateWithLifecycle()
    val bypass by SpamFilterPreferences.debugBypass.collectAsStateWithLifecycle()
    val flagged by SpamFilter.shared.flagged.collectAsStateWithLifecycle()

    DebugSectionHeader("Spam filter")
    DebugCard {
        PaperToggleRow(
            icon = PaperIcons.Funnel,
            title = "Filter spam",
            subtitle = null,
            checked = filterEnabled,
            onCheckedChange = SpamFilterPreferences::setEnabled
        )
        PaperDivider(startInset = PaperRowIconInset)
        PaperToggleRow(
            icon = PaperIcons.Flag,
            title = "Show spam in red",
            subtitle = "Marks messages instead of hiding them. ${flagged.size} marked since the last reset or limit change.",
            checked = bypass,
            onCheckedChange = SpamFilterPreferences::setDebugBypass,
            enabled = filterEnabled
        )
    }
}

/** Live tuning of the per-sender limits. */
@Composable
internal fun SpamLimitsDebugSection() {
    val tuning by SpamFilterPreferences.tuning.collectAsStateWithLifecycle()
    val update: (SpamTuning) -> Unit = SpamFilterPreferences::setTuning

    DebugSectionHeader(
        label = "Spam limits per sender",
        actionLabel = "Reset",
        actionEnabled = tuning != SpamTuning.DEFAULT,
        onAction = { update(SpamTuning.DEFAULT) }
    )
    DebugCard {
        TuningSlider("Message burst", { "$it messages" }, tuning.messageBurst, 1..30) {
            update(tuning.copy(messageBurst = it))
        }
        TuningSlider("Message refill", { "1 every $it s" }, tuning.secondsPerMessage, 1..60) {
            update(tuning.copy(secondsPerMessage = it))
        }
        TuningSlider("Characters", { "$it per minute" }, tuning.charactersPerMinute, 100..3000, step = 50) {
            update(tuning.copy(charactersPerMinute = it))
        }
        TuningSlider("Links", { "$it per minute" }, tuning.linksPerMinute, 0..10) {
            update(tuning.copy(linksPerMinute = it))
        }
        TuningSlider("Repeats allowed", { "$it near-copies" }, tuning.allowedRepeats, 0..10) {
            update(tuning.copy(allowedRepeats = it))
        }
        TuningSlider("Copies from other users allowed", { "$it near-copies" }, tuning.crossUserAllowedRepeats, 0..10) {
            update(tuning.copy(crossUserAllowedRepeats = it))
        }
        TuningSlider("Compare across users from", { "$it chars" }, tuning.crossUserMinLength, 4..100) {
            update(tuning.copy(crossUserMinLength = it))
        }
        TuningSlider("Near-copy match", { "≥ $it%" }, tuning.repeatSimilarityPercent, 50..100) {
            update(tuning.copy(repeatSimilarityPercent = it))
        }
        TuningSlider("Repeat window", { "$it min" }, tuning.repeatWindowMinutes, 1..60) {
            update(tuning.copy(repeatWindowMinutes = it))
        }
        TuningSlider("Repeated characters", { "≥ $it% self-match" }, tuning.selfMatchPercent, 50..100) {
            update(tuning.copy(selfMatchPercent = it))
        }
        TuningSlider("Repeated characters from", { "$it chars" }, tuning.selfMatchMinLength, 8..200, step = 4) {
            update(tuning.copy(selfMatchMinLength = it))
        }
        Spacer(Modifier.height(8.dp))
    }
    DebugFootnote("Changing a limit starts every sender with a full budget.")
}

@Composable
private fun TuningSlider(
    label: String,
    valueText: (Int) -> String,
    value: Int,
    range: IntRange,
    step: Int = 1,
    onCommit: (Int) -> Unit
) {
    DebugSlider(
        label = { label },
        value = value,
        range = range,
        step = step,
        valueText = valueText,
        onCommit = onCommit
    )
}
