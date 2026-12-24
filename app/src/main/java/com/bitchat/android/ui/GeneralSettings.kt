package com.bitchat.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSlider
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperToggleRow
import com.bitchat.android.nostr.NostrProofOfWork
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.spam.SpamFilterPreferences
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import kotlin.math.roundToInt

/** Background mode, push-to-talk, proof of work (with its difficulty) and the spam filter. */
@Composable
internal fun GeneralSettingsGroup(onBackgroundModeChanged: () -> Unit) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current

    LaunchedEffect(Unit) { PoWPreferenceManager.init(context) }
    val powEnabled by PoWPreferenceManager.powEnabled.collectAsState()
    val powDifficulty by PoWPreferenceManager.powDifficulty.collectAsState()
    val spamFilterEnabled by SpamFilterPreferences.enabled.collectAsState()
    var backgroundEnabled by remember { mutableStateOf(com.bitchat.android.service.MeshServicePreferences.isBackgroundEnabled(true)) }
    var liveVoiceEnabled by remember {
        mutableStateOf(com.bitchat.android.features.voice.LiveVoicePreferences.isEnabled(context))
    }

    PaperGroup(
        modifier = Modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(top = PaperSpacing.Group),
        title = stringResource(R.string.about_section_settings)
    ) {
        // Background Mode Toggle
        PaperToggleRow(
            icon = PaperIcons.Bluetooth,
            title = stringResource(R.string.about_background_title),
            subtitle = stringResource(R.string.about_background_desc),
            checked = backgroundEnabled,
            onCheckedChange = { enabled ->
                backgroundEnabled = enabled
                com.bitchat.android.service.MeshServicePreferences.setBackgroundEnabled(enabled)
                // What is worth asking for, and what Settings lists as missing, depends on it.
                onBackgroundModeChanged()
                if (!enabled) {
                    com.bitchat.android.service.MeshForegroundService.stop(context)
                } else {
                    com.bitchat.android.service.MeshForegroundService.start(context)
                }
            }
        )

        PaperDivider(startInset = PaperRowDividerInset)

        PaperToggleRow(
            icon = PaperIcons.Mic,
            title = stringResource(R.string.about_live_voice_title),
            subtitle = stringResource(R.string.about_live_voice_desc),
            checked = liveVoiceEnabled,
            onCheckedChange = { enabled ->
                liveVoiceEnabled = enabled
                com.bitchat.android.features.voice.LiveVoicePreferences.setEnabled(context, enabled)
            }
        )

        PaperDivider(startInset = PaperRowDividerInset)

        // Proof of Work Toggle, with its difficulty revealed underneath while it is on.
        PaperToggleRow(
            icon = PaperIcons.Gauge,
            title = stringResource(R.string.about_pow),
            subtitle = stringResource(R.string.about_pow_tip),
            checked = powEnabled,
            onCheckedChange = { PoWPreferenceManager.setPowEnabled(it) }
        )
        RowDetail(visible = powEnabled) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.sunken, PaperShapes.Well)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Wraps as a whole: with large text the value takes its own line instead of
                // breaking the word beside it.
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.about_difficulty),
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.ink,
                        modifier = Modifier.padding(end = 12.dp)
                    )
                    AnimatedCountLabel(
                        count = powDifficulty,
                        text = stringResource(
                            R.string.about_difficulty_value,
                            powDifficulty,
                            NostrProofOfWork.estimateMiningTime(powDifficulty)
                                ?: stringResource(R.string.pow_under_a_second)
                        ),
                        style = PaperType.monoValue,
                        color = palette.inkMuted
                    )
                }

                PaperSlider(
                    value = powDifficulty.toFloat(),
                    onValueChange = { PoWPreferenceManager.setPowDifficulty(it.roundToInt()) },
                    valueRange = 0f..32f,
                    steps = 31
                )

                AnimatedCountLabel(
                    count = powDifficulty,
                    text = when {
                        powDifficulty == 0 -> stringResource(R.string.about_pow_desc_none)
                        powDifficulty <= 8 -> stringResource(R.string.about_pow_desc_very_low)
                        powDifficulty <= 12 -> stringResource(R.string.about_pow_desc_low)
                        powDifficulty <= 16 -> stringResource(R.string.about_pow_desc_medium)
                        powDifficulty <= 20 -> stringResource(R.string.about_pow_desc_high)
                        powDifficulty <= 24 -> stringResource(R.string.about_pow_desc_very_high)
                        else -> stringResource(R.string.about_pow_desc_extreme)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            }
        }

        PaperDivider(startInset = PaperRowDividerInset)

        // Spam Filter Toggle
        PaperToggleRow(
            icon = PaperIcons.Funnel,
            title = stringResource(R.string.about_spam_filter_title),
            subtitle = stringResource(R.string.about_spam_filter_desc),
            checked = spamFilterEnabled,
            onCheckedChange = { SpamFilterPreferences.setEnabled(it) }
        )
    }
}
