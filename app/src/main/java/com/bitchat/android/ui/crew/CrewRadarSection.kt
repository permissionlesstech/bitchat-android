package com.bitchat.android.ui.crew

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.groups.crew.CrewMemberPin
import com.bitchat.android.groups.crew.CrewRadarCenter
import com.bitchat.android.ui.groups.SecondaryText
import com.bitchat.android.ui.theme.LocalPaperPalette

@Composable
internal fun CrewRadarSection(
    state: CrewRadarState,
    center: CrewRadarCenter?,
    others: List<CrewMemberPin>,
    actions: CrewRadarActions,
    heading: () -> Float?
) {
    val palette = LocalPaperPalette.current
    val centerPin = (center as? CrewRadarCenter.Member)?.pin
    val around = others.mapNotNull { pin ->
        pin.location?.value?.takeIf { pin.fingerprint != centerPin?.fingerprint }?.let { pin to it }
    }
    if (center == null || around.isEmpty()) {
        // The switch to start sharing sits right above.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(PaperSpacing.Card),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            PaperRowIcon(
                icon = PaperIcons.Radar,
                tint = if (center != null) palette.action else palette.inkFaint
            )
            SecondaryText(
                text = when {
                    centerPin != null -> stringResource(R.string.crew_radar_one_pin, centerPin.nickname)
                    // Our own position is in, but nobody else's yet.
                    center != null -> stringResource(R.string.crew_radar_no_other_pins)
                    else -> stringResource(R.string.crew_radar_no_pins)
                },
                modifier = Modifier.weight(1f)
            )
        }
        return
    }
    val vectors = around.map { (pin, location) ->
        RadarMember(
            pin = pin,
            vector = center.vectorTo(location),
            color = crewMemberColor(pin, isSelf = false),
            isUrgent = pin.checkIn?.value?.status?.isUrgent == true
        )
    }
    val scaleMeters = radarScaleMeters(vectors.maxOf { it.vector.distanceMeters })
    val centerLine = when (center) {
        is CrewRadarCenter.Self ->
            if (center.isShared) null else stringResource(R.string.crew_radar_center_local)
        is CrewRadarCenter.Member -> stringResource(R.string.crew_radar_center_member, center.pin.nickname)
        is CrewRadarCenter.Middle -> stringResource(R.string.crew_radar_center_middle)
    }
    val memberDescriptions = vectors.map {
        stringResource(
            R.string.cd_crew_radar_member,
            it.pin.nickname,
            formatCrewDistance(it.vector.distanceMeters),
            stringResource(it.vector.cardinal.labels().spoken)
        )
    }
    val summary = stringResource(
        R.string.cd_crew_radar_summary,
        listOfNotNull(centerLine, memberDescriptions.joinToString("; ")).joinToString(". ")
    )
    val mark = when (center) {
        is CrewRadarCenter.Self -> RadarCenterMark.Self(palette.accentOrange, center.isShared)
        is CrewRadarCenter.Member -> RadarCenterMark.Member(
            center.pin,
            crewMemberColor(center.pin, isSelf = false),
            center.pin.checkIn?.value?.status?.isUrgent == true
        )
        is CrewRadarCenter.Middle -> RadarCenterMark.Middle
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = if (centerLine != null) 14.dp else 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    // The chip sits in the corner that the round radar leaves free.
                    .padding(top = if (state.hasCompass) 36.dp else 6.dp, start = 8.dp, end = 8.dp)
                    .align(Alignment.Center)
                    .widthIn(max = 380.dp)
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clearAndSetSemantics { contentDescription = summary }
            ) {
                RadarSweep(
                    targets = vectors.map { it.target(scaleMeters, palette.accentRed) },
                    color = palette.instrument,
                    heading = heading,
                    modifier = Modifier.fillMaxSize()
                )
                CrewRadarCanvas(
                    members = vectors,
                    scaleMeters = scaleMeters,
                    centerMark = mark,
                    heading = heading,
                    // Its own layer, so that the sweep does not lay out every label again.
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer()
                )
            }
            if (state.hasCompass) {
                CompassChip(
                    isOn = state.followsPhone,
                    onChange = actions.onFollowsPhoneChange,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 2.dp, end = 10.dp)
                )
            }
        }
        if (centerLine != null) {
            Text(
                text = centerLine,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = palette.inkMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = PaperSpacing.Card)
                    .clearAndSetSemantics { }
            )
        }
    }
}

/** Puts us on the radar without telling anyone. */
@Composable
internal fun CrewPositionControl(state: CrewRadarState, actions: CrewRadarActions) {
    PaperDivider()
    CrewSwitchRow(
        title = stringResource(R.string.crew_show_position),
        subtitle = stringResource(
            if (state.showsPosition && state.positionBlocker == CrewLocationBlocker.NONE &&
                state.localPosition == null
            ) {
                R.string.crew_share_locating
            } else {
                R.string.crew_show_position_note
            }
        ),
        isOn = state.showsPosition,
        onChange = actions.onShowsPositionChange
    )
    if (state.positionBlocker != CrewLocationBlocker.NONE) {
        PaperDivider()
        CrewLocationBlockerRow(state.positionBlocker, actions.onResolvePositionBlocker)
    }
}

@Composable
private fun CompassChip(isOn: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    // On is solid ink, so it never reads as a disabled grey; off is a plain outlined card.
    val tint = if (isOn) palette.onAction else palette.inkMuted
    val bg = if (isOn) palette.action else palette.card
    val description = stringResource(R.string.cd_crew_compass)
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(PaperShapes.Pill)
            .toggleable(value = isOn, role = Role.Switch, onValueChange = onChange)
            .clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .clip(PaperShapes.Pill)
                .background(bg)
                .then(
                    if (isOn) Modifier
                    else Modifier.border(1.dp, palette.hairline, PaperShapes.Pill)
                )
                .defaultMinSize(minHeight = 32.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(PaperIcons.Compass, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.crew_compass),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (isOn) FontWeight.SemiBold else FontWeight.Medium
                ),
                color = tint
            )
        }
    }
}
