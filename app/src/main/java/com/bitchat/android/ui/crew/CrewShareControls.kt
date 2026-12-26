package com.bitchat.android.ui.crew

import android.text.format.DateUtils
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.PaperSwitch
import com.bitchat.android.core.ui.component.paper.easedTextHeight
import com.bitchat.android.groups.crew.CrewPinSharer
import com.bitchat.android.groups.crew.CrewShare
import com.bitchat.android.groups.crew.CrewShareDuration
import com.bitchat.android.groups.crew.CrewShareHealth
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import kotlin.math.roundToInt

/**
 * Our live location. While sharing works it is one row, so that the radar follows right after
 * it; otherwise it is a card with the duration to pick and whatever keeps sharing from working.
 */
@Composable
internal fun CrewShareControl(state: CrewRadarState, actions: CrewRadarActions) {
    // The state goes along, so that the card on its way out keeps what it said.
    PaperSwap(
        state = state,
        contentKey = { it.share != null && it.blocker == CrewLocationBlocker.NONE }
    ) { shown ->
        val share = shown.share
        if (share != null && shown.blocker == CrewLocationBlocker.NONE) {
            LiveShareCard(share, shown, actions)
        } else {
            PaperCard(modifier = Modifier.fillMaxWidth()) { ShareCard(shown, actions) }
        }
    }
}

/** What sharing is doing right now, and whether that is a problem the user should see. */
@Composable
internal fun crewShareStatus(share: CrewShare?, health: CrewShareHealth): Pair<String, Boolean> = when {
    share == null -> stringResource(
        R.string.crew_share_off_hint,
        crewSeconds(CrewPinSharer.UPDATE_INTERVAL_MS)
    ) to false
    else -> when (health) {
        CrewShareHealth.IDLE, CrewShareHealth.LOCATING ->
            stringResource(R.string.crew_share_locating) to false
        CrewShareHealth.LIVE -> stringResource(R.string.crew_share_live) to false
        CrewShareHealth.NO_FIX -> stringResource(R.string.crew_share_no_fix) to true
        CrewShareHealth.UNAVAILABLE -> stringResource(R.string.crew_share_unavailable) to true
        CrewShareHealth.NOT_SENT -> stringResource(R.string.crew_share_not_sent) to true
    }
}

/**
 * Two lines and a switch, the same whether sharing is on or off, so that turning it on only
 * folds the rest of the card away. Stacked, so that nothing competes for width on a small phone.
 */
@Composable
private fun ShareRow(
    modifier: Modifier = Modifier,
    text: @Composable BoxScope.() -> Unit,
    switch: @Composable () -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(end = PaperSpacing.Card),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            // Taller than the switch, so that this alone gives the row its height.
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 64.dp),
            contentAlignment = Alignment.CenterStart,
            content = text
        )
        Spacer(modifier = Modifier.width(8.dp))
        switch()
    }
}

/** A [ShareRow] of a title and what the switch does, tappable as a whole. */
@Composable
internal fun CrewSwitchRow(
    title: String,
    subtitle: String,
    isOn: Boolean,
    onChange: (Boolean) -> Unit,
    isProblem: Boolean = false
) {
    val palette = LocalPaperPalette.current
    ShareRow(
        modifier = Modifier.toggleable(value = isOn, role = Role.Switch, onValueChange = onChange),
        text = {
            Column(
                modifier = Modifier.padding(ShareTextPadding),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = palette.ink
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isProblem) palette.accentRed else palette.inkMuted,
                    modifier = Modifier.easedTextHeight().semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        },
        switch = { PaperSwitch(checked = isOn, onCheckedChange = null) }
    )
}

private val ShareTextPadding = PaddingValues(start = PaperSpacing.Card, top = 10.dp, bottom = 10.dp)

/** The time left opens the durations beneath it; picking one starts the share again from now. */
@Composable
private fun LiveShareCard(share: CrewShare, state: CrewRadarState, actions: CrewRadarActions) {
    val palette = LocalPaperPalette.current
    val (status, isProblem) = crewShareStatus(state.share, state.shareHealth)
    val tint = if (isProblem) palette.accentRed else palette.accentGreen
    val switchDescription = stringResource(R.string.crew_share_title)
    val left = crewShareTimeLeft(share, state.nowMs)
    val leftDescription = stringResource(R.string.cd_crew_share_duration, left)
    var isChoosing by rememberSaveable { mutableStateOf(false) }
    val arrowTurn by animateFloatAsState(
        if (isChoosing) 180f else 0f,
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "crewShareDurations"
    )
    val press = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .crewTintedCard(tint)
            // The whole card answers a press, not just the part beside the switch.
            .indication(press, LocalIndication.current)
    ) {
        ShareRow(
            text = {
                // Behind the text rather than around it: the status is announced when it
                // changes, the time left is not.
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clickable(
                            interactionSource = press,
                            indication = null,
                            role = Role.Button
                        ) { isChoosing = !isChoosing }
                        .semantics {
                            contentDescription = leftDescription
                            if (isChoosing) {
                                collapse { isChoosing = false; true }
                            } else {
                                expand { isChoosing = true; true }
                            }
                        }
                )
                Column(
                    modifier = Modifier.padding(ShareTextPadding),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PaperReveal(
                            visible = state.shareHealth == CrewShareHealth.LIVE,
                            style = PaperRevealStyle.Inline
                        ) {
                            PaperDot(
                                color = palette.accentGreen,
                                size = 7.dp,
                                modifier = Modifier.padding(end = 8.dp)
                            )
                        }
                        Text(
                            text = status,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = tint,
                            modifier = Modifier.easedTextHeight().semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                    Row(
                        modifier = Modifier.clearAndSetSemantics { },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = left,
                            style = PaperType.monoValue.copy(textDirection = TextDirection.Content),
                            color = palette.inkMuted
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Icon(
                            PaperIcons.ChevronDown,
                            contentDescription = null,
                            tint = palette.inkMuted,
                            modifier = Modifier
                                .size(16.dp)
                                .graphicsLayer { rotationZ = arrowTurn }
                        )
                    }
                }
            },
            switch = {
                PaperSwitch(
                    checked = true,
                    onCheckedChange = actions.onSharingChange,
                    modifier = Modifier.semantics { contentDescription = switchDescription },
                    // Green, like the card it sits in.
                    checkedColor = palette.accentGreen,
                    onCheckedColor = palette.onAccentGreen
                )
            }
        )
        PaperReveal(visible = isChoosing) {
            Box(
                modifier = Modifier.padding(
                    start = PaperSpacing.Card,
                    end = PaperSpacing.Card,
                    top = 2.dp,
                    bottom = 14.dp
                )
            ) {
                CrewShareDurationPicker(
                    selected = share.duration,
                    onSelect = {
                        isChoosing = false
                        actions.onDurationChange(it)
                    },
                    // The usual track would disappear into the tinted card.
                    trackColor = palette.ink.copy(alpha = 0.08f)
                )
            }
        }
    }
}

@Composable
private fun ShareCard(state: CrewRadarState, actions: CrewRadarActions) {
    val (status, isProblem) = crewShareStatus(state.share, state.shareHealth)
    CrewSwitchRow(
        title = stringResource(R.string.crew_share_title),
        subtitle = status,
        isOn = state.isSharing,
        onChange = actions.onSharingChange,
        isProblem = isProblem
    )
    CrewRevealedBlocker(state.blocker, actions.onResolveShareBlocker)
    Column(
        modifier = Modifier.padding(start = PaperSpacing.Card, end = PaperSpacing.Card, top = 2.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        CrewShareDurationPicker(state.duration, actions.onDurationChange)
        CrewNoteText(
            stringResource(
                R.string.crew_share_note,
                crewMinutes(CrewPinSharer.PIN_TTL_SECONDS * 1000L)
            )
        )
    }
}

@Composable
internal fun crewShareTimeLeft(share: CrewShare, nowMs: Long): String {
    val untilMs = share.untilMs ?: return stringResource(CrewShareDuration.UNTIL_STOPPED.label())
    val leftMs = (untilMs - nowMs).coerceAtLeast(0)
    return if (leftMs >= 2 * DateUtils.HOUR_IN_MILLIS) {
        // To the nearest hour, so that a share of three hours does not start out at two.
        val hours = (leftMs.toDouble() / DateUtils.HOUR_IN_MILLIS).roundToInt()
        pluralStringResource(R.plurals.crew_hours_left, hours, hours)
    } else {
        val minutes = ((leftMs + DateUtils.MINUTE_IN_MILLIS - 1) / DateUtils.MINUTE_IN_MILLIS)
            .toInt().coerceAtLeast(1)
        pluralStringResource(R.plurals.crew_minutes_left, minutes, minutes)
    }
}
