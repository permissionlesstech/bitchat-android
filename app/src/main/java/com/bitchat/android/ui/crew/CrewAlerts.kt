package com.bitchat.android.ui.crew

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.ConfirmationDialog
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.groups.crew.CrewGeo
import com.bitchat.android.groups.crew.CrewLocationBeacon
import com.bitchat.android.groups.crew.CrewMemberPin
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette

/** The latest of [alerts], and how many more there are. */
@Composable
internal fun crewAlertText(alerts: List<CrewMemberPin>): String {
    val pin = alerts.first()
    return stringResource(
        if (pin.checkIn?.value?.status == CrewCheckInStatus.SOS) R.string.crew_alert_sos
        else R.string.crew_alert_need_help,
        pin.nickname
    ) + if (alerts.size > 1) " +${alerts.size - 1}" else ""
}

/** A red bar under a group chat's header while someone asks for help. Opens the radar. */
@Composable
internal fun CrewAlertBar(alerts: List<CrewMemberPin>, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    if (alerts.isEmpty()) return
    val palette = LocalPaperPalette.current
    val text = crewAlertText(alerts)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = CrewAlertBarHeight)
            .background(palette.accentRed)
            .clickable(onClickLabel = stringResource(R.string.cd_crew_radar), onClick = onOpen)
            .padding(horizontal = PaperSpacing.Screen, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Assertive },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(PaperIcons.Siren, contentDescription = null, tint = palette.onAccentRed, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = palette.onAccentRed,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Icon(PaperIcons.ChevronRight, contentDescription = null, tint = palette.onAccentRed, modifier = Modifier.size(16.dp))
    }
}

internal val CrewAlertBarHeight = 44.dp

/**
 * Keeps a list that is at its top there when an alert arrives. A lazy list otherwise holds on to
 * what was first, which would leave the alert out of sight above it. A list scrolled further down
 * stays put, so that nothing moves under a finger.
 */
@Composable
internal fun rememberCrewAlertListState(urgentFingerprints: List<String>): LazyListState {
    val listState = rememberLazyListState()
    DisposableEffect(urgentFingerprints) {
        if (!listState.canScrollBackward) listState.requestScrollToItem(0)
        onDispose { }
    }
    return listState
}

/** Confirms Need help or SOS, which alert the whole group at once. */
@Composable
internal fun UrgentCheckInDialog(
    status: CrewCheckInStatus,
    groupName: String,
    includesPin: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val (title, confirm) = if (status == CrewCheckInStatus.SOS) {
        R.string.crew_confirm_sos_title to R.string.crew_confirm_send_sos
    } else {
        R.string.crew_confirm_need_help_title to R.string.crew_confirm_send_need_help
    }
    ConfirmationDialog(
        title = stringResource(title),
        text = stringResource(
            if (includesPin) R.string.crew_confirm_urgent_text_with_pin
            else R.string.crew_confirm_urgent_text,
            groupName
        ),
        confirm = confirm,
        onConfirm = onConfirm,
        onDismiss = onDismiss
    )
}

@Composable
internal fun CrewAlertCard(
    pin: CrewMemberPin,
    reference: CrewLocationBeacon?,
    nowMs: Long,
    heading: () -> Float?,
    /** Null once we show or share our position, and only wait for it or for [blocker]. */
    onShowPosition: (() -> Unit)?,
    blocker: CrewLocationBlocker,
    onResolveBlocker: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val checkIn = pin.checkIn ?: return
    val status = checkIn.value.status
    val location = pin.location?.value
    val vector = if (reference != null && location != null) {
        CrewGeo.relativeVector(reference, location)
    } else {
        null
    }
    val title = stringResource(
        if (status == CrewCheckInStatus.SOS) R.string.crew_alert_sos else R.string.crew_alert_need_help,
        pin.nickname
    )
    val meta = listOfNotNull(
        crewRelativeTime(checkIn.sentAtMs, nowMs),
        pin.batteryPercent?.let { stringResource(R.string.crew_alert_battery, it) }
    ).joinToString(" · ")
    val distance = vector?.let { formatCrewDistance(it.distanceMeters) }
    val direction = vector?.let { stringResource(it.cardinal.labels().spoken) }
    val detail = listOfNotNull(
        location?.accuracyMeters?.takeIf { it in 1 until 0xFFFF }
            ?.let { stringResource(R.string.crew_accuracy, formatCrewDistance(it.toDouble())) },
        pin.location?.let { crewRelativeTime(it.sentAtMs, nowMs) }
    ).joinToString(" · ")
    val description = listOfNotNull(
        title,
        meta,
        vector?.let {
            stringResource(R.string.cd_crew_radar_member, pin.nickname, distance!!, direction!!)
        }
    ).joinToString(", ")

    Column(
        modifier = Modifier
            .crewTintedCard(palette.accentRed)
    ) {
        Column(
            modifier = Modifier
                .padding(PaperSpacing.Card)
                .clearAndSetSemantics {
                    contentDescription = description
                    liveRegion = LiveRegionMode.Assertive
                }
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CrewMemberAvatar(pin)
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = palette.accentRed
                    )
                    MonoLabel(text = meta, color = palette.inkMuted)
                }
            }
            if (vector != null) {
                Spacer(modifier = Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CrewBearingArrow(vector, palette.accentRed, 30.dp, heading)
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = distance!!,
                        fontFamily = BitchatFontFamily,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.ink
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = direction!!,
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.ink
                        )
                        if (detail.isNotEmpty()) {
                            MonoLabel(text = detail, color = palette.inkFaint)
                        }
                    }
                }
            }
        }
        // What is missing before the way can be shown.
        if (vector == null && location != null) when {
            blocker != CrewLocationBlocker.NONE -> CrewLocationBlockerRow(blocker, onResolveBlocker)
            onShowPosition == null -> Text(
                text = stringResource(R.string.crew_share_locating),
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted,
                modifier = Modifier.padding(start = PaperSpacing.Card, end = PaperSpacing.Card, bottom = 14.dp)
            )
            else -> PaperButton(
                text = stringResource(R.string.crew_alert_show_position),
                onClick = onShowPosition,
                style = PaperButtonStyle.Tonal,
                compact = true,
                modifier = Modifier.padding(start = PaperSpacing.Card, bottom = 10.dp)
            )
        }
    }
}
