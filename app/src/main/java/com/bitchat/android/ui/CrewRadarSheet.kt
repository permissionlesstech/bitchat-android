package com.bitchat.android.ui

import android.app.Application
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.ShareLocation
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperBadge
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwitch
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.CrewCardinal
import com.bitchat.android.groups.CrewCheckInStatus
import com.bitchat.android.groups.CrewGeo
import com.bitchat.android.groups.CrewLocationBeacon
import com.bitchat.android.groups.CrewMemberPin
import com.bitchat.android.groups.CrewPinSharer
import com.bitchat.android.groups.CrewRadarCenter
import com.bitchat.android.groups.CrewRelativeVector
import com.bitchat.android.groups.CrewShare
import com.bitchat.android.groups.CrewShareDuration
import com.bitchat.android.groups.CrewShareHealth
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.ui.theme.colorForPeer
import java.text.NumberFormat
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay

/** Divider inset for member rows led by a [PeerAvatar]. */
private val CrewMemberDividerInset = PaperSpacing.Card + 44.dp + 12.dp

/** What the crew radar shows: pins of current members only, already pruned for [nowMs]. */
@Immutable
internal data class CrewRadarState(
    val groupName: String,
    val memberCount: Int,
    val myFingerprint: String,
    val pins: List<CrewMemberPin>,
    val nowMs: Long,
    /** Our live location share with this group, or null when we do not share. */
    val share: CrewShare?,
    val shareHealth: CrewShareHealth,
    /** The duration picked for sharing; the running share's while sharing. */
    val duration: CrewShareDuration,
    val lastCheckIn: CrewCheckInOutcome?,
    /** What keeps sharing from working, shown only while sharing is on or being turned on. */
    val blocker: CrewLocationBlocker,
    val hasCompass: Boolean,
    /** Whether the radar turns with the phone rather than keeping north up. */
    val followsPhone: Boolean,
    /**
     * Our position read on this device only, while the app's location setting allows it. Never
     * sent; centers the radar on us while we do not share.
     */
    val localPosition: CrewLocationBeacon? = null
) {
    val isSharing: Boolean get() = share != null

    /** What the radar is centered on, and so what distances are measured from. */
    val center: CrewRadarCenter? get() = CrewRadarCenter.choose(myFingerprint, pins, localPosition)
}

/** What the user can do on the crew radar. */
@Immutable
internal class CrewRadarActions(
    val onSharingChange: (Boolean) -> Unit,
    /** While sharing, picking a duration starts it again from now. */
    val onDurationChange: (CrewShareDuration) -> Unit,
    val onResolveBlocker: () -> Unit,
    /** Urgent statuses are confirmed by the caller before they are sent. */
    val onCheckIn: (CrewCheckInStatus) -> Unit,
    val onFollowsPhoneChange: (Boolean) -> Unit
)

/**
 * Crew Mode for a private group: anyone who asked for help first, our own live location, a radar
 * of the members' live locations that turns with the phone, the crew and check-ins. Works
 * offline; distances are measured from our own last pin, so the screen never reads the location
 * by itself.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CrewRadarSheet(
    group: BitchatGroup,
    myFingerprint: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val application = context.applicationContext as Application
    val crew: CrewRadarViewModel = viewModel(key = "crew-radar-${group.peerID}") {
        CrewRadarViewModel(application, group.peerID)
    }
    val storedPins by crew.pins.collectAsStateWithLifecycle()
    val share by crew.share.collectAsStateWithLifecycle()
    val shareHealth by crew.shareHealth.collectAsStateWithLifecycle()
    val lastCheckIn by crew.lastCheckIn.collectAsStateWithLifecycle()
    val ownPosition by crew.ownPosition.collectAsStateWithLifecycle()
    val nowMs = rememberClock()

    val members = remember(group) { group.members.mapTo(HashSet()) { it.fingerprint } }
    val pins = remember(storedPins, nowMs, members) {
        storedPins.mapNotNull { it.pruned(nowMs) }.filter { it.fingerprint in members }
    }

    val locationManager = remember { LocationChannelManager.getInstance(application) }
    val access = rememberCrewLocationAccess(locationManager)

    var pickedDuration by rememberSaveable(group.peerID) {
        mutableStateOf(share?.duration ?: CrewShareDuration.DEFAULT)
    }
    // Sharing was switched on while location still needed the user's go-ahead.
    var wantsSharing by rememberSaveable(group.peerID) { mutableStateOf(false) }
    LaunchedEffect(wantsSharing, access.blocker) {
        if (wantsSharing && access.blocker == CrewLocationBlocker.NONE) {
            wantsSharing = false
            crew.startSharing(pickedDuration)
        }
    }
    var followsPhone by rememberSaveable { mutableStateOf(true) }
    val hasCompass = remember(context) { hasCompass(context) }
    var confirming by remember { mutableStateOf<CrewCheckInStatus?>(null) }

    val state = CrewRadarState(
        groupName = group.name,
        memberCount = group.members.size,
        myFingerprint = myFingerprint,
        pins = pins,
        nowMs = nowMs,
        share = share,
        shareHealth = shareHealth,
        duration = share?.duration ?: pickedDuration,
        lastCheckIn = lastCheckIn?.takeIf { it.isLiveAt(nowMs) },
        blocker = access.blocker.takeIf { share != null || wantsSharing } ?: CrewLocationBlocker.NONE,
        hasCompass = hasCompass,
        followsPhone = followsPhone,
        localPosition = ownPosition
    )
    val center = remember(state.myFingerprint, pins, ownPosition) { state.center }
    val actions = CrewRadarActions(
        onSharingChange = { enabled ->
            when {
                !enabled -> {
                    wantsSharing = false
                    crew.stopSharing()
                }
                access.blocker == CrewLocationBlocker.NONE -> crew.startSharing(pickedDuration)
                else -> {
                    wantsSharing = true
                    access.request()
                }
            }
        },
        onDurationChange = { duration ->
            pickedDuration = duration
            if (share != null) crew.startSharing(duration)
        },
        onResolveBlocker = access.request,
        onCheckIn = { status -> if (status.isUrgent) confirming = status else crew.checkIn(status) },
        onFollowsPhoneChange = { followsPhone = it }
    )
    val heading = rememberDeviceHeading(
        enabled = hasCompass && followsPhone && center != null,
        // Only for the declination, computed on the device.
        referenceLatitude = center?.latitude,
        referenceLongitude = center?.longitude
    )

    BitchatBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxSize()) {
            BitchatSheetTopBar(
                title = { CrewSheetTitle(state.groupName, state.memberCount) },
                onClose = onDismiss
            )
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = PaperSpacing.Screen,
                    end = PaperSpacing.Screen,
                    top = 8.dp,
                    bottom = 32.dp
                ),
                verticalArrangement = Arrangement.spacedBy(PaperSpacing.Group)
            ) {
                crewRadarItems(state, center, actions, heading = { heading.value })
            }
        }
    }

    confirming?.let { status ->
        UrgentCheckInDialog(
            status = status,
            groupName = group.name,
            includesPin = share != null,
            onConfirm = { crew.checkIn(status) },
            onDismiss = { confirming = null }
        )
    }
}

@Composable
private fun CrewSheetTitle(groupName: String, memberCount: Int) {
    val palette = LocalPaperPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PaperRowIcon(
            icon = Icons.Outlined.Radar,
            tint = palette.accentGreen
        )
        Column {
            Text(
                text = stringResource(R.string.crew_radar_title),
                style = PaperType.title,
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() }
            )
            // Separate texts so the group name keeps its "#" in front in RTL layouts.
            Row {
                Text(
                    text = "#$groupName",
                    style = PaperType.monoValue.copy(fontSize = 11.sp),
                    color = palette.inkFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Text(
                    text = " · " +
                        pluralStringResource(R.plurals.crew_member_count, memberCount, memberCount),
                    style = PaperType.monoValue.copy(fontSize = 11.sp),
                    color = palette.inkFaint,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * The sheet's content, without any state of its own. [heading] is where the phone points, read
 * only while drawing so that turning the phone does not recompose the list.
 */
internal fun LazyListScope.crewRadarItems(
    state: CrewRadarState,
    center: CrewRadarCenter?,
    actions: CrewRadarActions,
    heading: () -> Float?
) {
    // Directions need our own position; without it, the radar shows the crew around one another.
    val reference = (center as? CrewRadarCenter.Self)?.location
    val turning = { if (state.followsPhone) heading() else null }
    val others = state.pins.filter { it.fingerprint != state.myFingerprint }
    // A member alone at the center draws no radar, so the roster measures nothing from them.
    val rosterCenter = center.takeIf { center !is CrewRadarCenter.Member ||
        others.any { it.location != null && it.fingerprint != center.pin.fingerprint } }
    val urgent = others.filter { it.checkIn?.value?.status?.isUrgent == true }
        .sortedByDescending { it.checkIn?.sentAtMs }

    urgent.forEach { pin ->
        item(key = "alert-${pin.fingerprint}") {
            AlertCard(pin, reference, state.nowMs, turning)
        }
    }
    // Right under the alerts, so that sharing is always one tap from being turned off.
    item(key = "share") {
        ShareControl(state, actions)
    }
    item(key = "radar") {
        Column {
            PaperSectionHeader(text = stringResource(R.string.crew_section_radar))
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                RadarSection(state, center, others, actions, turning)
            }
        }
    }
    // With no one sharing, the radar already says so.
    if (state.pins.isNotEmpty()) item(key = "crew") {
        Column {
            PaperSectionHeader(
                text = stringResource(R.string.crew_members),
                trailing = {
                    PaperBadge(text = NumberFormat.getIntegerInstance().format(state.pins.size))
                }
            )
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                rosterOrder(state.pins, state.myFingerprint, rosterCenter).forEachIndexed { index, pin ->
                    if (index > 0) PaperDivider(startInset = CrewMemberDividerInset)
                    MemberRow(
                        pin = pin,
                        isSelf = pin.fingerprint == state.myFingerprint,
                        center = rosterCenter,
                        nowMs = state.nowMs,
                        heading = turning
                    )
                }
            }
        }
    }
    item(key = "check-in") {
        Column {
            PaperSectionHeader(text = stringResource(R.string.crew_check_in))
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                CheckInSection(state.lastCheckIn, actions.onCheckIn)
            }
            CheckInNotes(state.isSharing, state.lastCheckIn)
            Spacer(modifier = Modifier.height(14.dp))
            PaperButton(
                text = stringResource(R.string.crew_send_sos),
                onClick = { actions.onCheckIn(CrewCheckInStatus.SOS) },
                style = PaperButtonStyle.Destructive,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
    item(key = "footer") {
        PrivacyFooter()
    }
}

/**
 * Urgent members first, then everyone else from nearest to farthest from the radar's center,
 * and ourselves last.
 */
private fun rosterOrder(
    pins: List<CrewMemberPin>,
    myFingerprint: String,
    center: CrewRadarCenter?
): List<CrewMemberPin> = pins.sortedWith(
    compareByDescending<CrewMemberPin> { it.checkIn?.value?.status?.isUrgent == true }
        .thenBy { it.fingerprint == myFingerprint }
        .thenBy { pin ->
            val location = pin.location?.value
            if (center != null && location != null) center.vectorTo(location).distanceMeters
            else Double.MAX_VALUE
        }
)

private fun CrewRadarCenter.vectorTo(location: CrewLocationBeacon): CrewRelativeVector =
    CrewGeo.relativeVector(latitude, longitude, location.latitude, location.longitude)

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

// Building blocks

/** The colour of a member everywhere in the app; ours is the self accent. */
@Composable
private fun memberColor(pin: CrewMemberPin, isSelf: Boolean): Color {
    val palette = LocalPaperPalette.current
    return if (isSelf) palette.accentOrange else colorForPeer(PeerIdentity.mesh(pin.fingerprint), palette)
}

@Composable
private fun MemberAvatar(pin: CrewMemberPin, isSelf: Boolean, showStatus: Boolean = true) {
    val status = pin.checkIn?.value?.status?.takeIf { showStatus }
    PeerAvatar(
        name = pin.nickname,
        color = memberColor(pin, isSelf),
        badge = status?.let { { Text(it.emoji, fontSize = 10.sp) } }
    )
}

/** Points toward [vector], turned with the phone when [heading] is known. */
@Composable
private fun BearingArrow(vector: CrewRelativeVector, tint: Color, size: Dp, heading: () -> Float?) {
    Icon(
        Icons.Filled.Navigation,
        contentDescription = null,
        tint = tint,
        modifier = Modifier
            .size(size)
            .graphicsLayer { rotationZ = CrewHeading.onScreen(vector.bearingDegrees, heading()) }
    )
}

// Alerts

@Composable
private fun AlertCard(
    pin: CrewMemberPin,
    reference: CrewLocationBeacon?,
    nowMs: Long,
    heading: () -> Float?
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
        relativeTime(checkIn.sentAtMs, nowMs),
        pin.batteryPercent?.let { stringResource(R.string.crew_alert_battery, it) }
    ).joinToString(" · ")
    val distance = vector?.let { formatDistance(it.distanceMeters) }
    val direction = vector?.let { stringResource(it.cardinal.labels().spoken) }
    val detail = listOfNotNull(
        location?.accuracyMeters?.takeIf { it in 1 until 0xFFFF }
            ?.let { stringResource(R.string.crew_accuracy, formatDistance(it.toDouble())) },
        pin.location?.let { stringResource(R.string.crew_member_pin_age, relativeTime(it.sentAtMs, nowMs)) }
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
            .fillMaxWidth()
            .clip(PaperShapes.Card)
            .background(palette.accentRed.copy(alpha = if (palette.isDark) 0.14f else 0.08f))
            .border(1.dp, palette.accentRed.copy(alpha = if (palette.isDark) 0.45f else 0.35f), PaperShapes.Card)
            .padding(PaperSpacing.Card)
            .clearAndSetSemantics {
                contentDescription = description
                liveRegion = LiveRegionMode.Assertive
            }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MemberAvatar(pin, isSelf = false)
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
        if (vector == null && location != null) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.crew_alert_share_to_see),
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted
            )
        }
        if (vector != null) {
            Spacer(modifier = Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                BearingArrow(vector, palette.accentRed, 30.dp, heading)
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
}

// Radar

@Composable
private fun RadarSection(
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
                icon = Icons.Outlined.Radar,
                tint = if (center != null) palette.accentGreen else palette.inkFaint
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
            color = memberColor(pin, isSelf = false),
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
            formatDistance(it.vector.distanceMeters),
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
            memberColor(center.pin, isSelf = false),
            center.pin.checkIn?.value?.status?.isUrgent == true
        )
        is CrewRadarCenter.Middle -> RadarCenterMark.Middle
    }
    val isTurning by remember(state.followsPhone) {
        derivedStateOf { heading() != null }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (state.hasCompass) 4.dp else 10.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (state.hasCompass) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.End
            ) {
                FollowPhoneChip(state.followsPhone, actions.onFollowsPhoneChange)
            }
        }
        RadarCanvas(
            members = vectors,
            scaleMeters = scaleMeters,
            centerMark = mark,
            heading = heading,
            modifier = Modifier
                .padding(horizontal = 8.dp)
                .widthIn(max = 380.dp)
                .fillMaxWidth()
                .aspectRatio(1f)
                .clearAndSetSemantics { contentDescription = summary }
        )
        Column(
            modifier = Modifier
                .padding(horizontal = PaperSpacing.Card)
                .clearAndSetSemantics { },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (centerLine != null) {
                Text(
                    text = centerLine,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = palette.inkMuted,
                    textAlign = TextAlign.Center
                )
            }
            MonoLabel(
                text = stringResource(
                    if (isTurning) R.string.crew_radar_scale_heading else R.string.crew_radar_scale,
                    formatDistance(scaleMeters)
                ),
                color = palette.inkFaint
            )
        }
    }
}

@Composable
private fun FollowPhoneChip(isOn: Boolean, onChange: (Boolean) -> Unit) {
    val palette = LocalPaperPalette.current
    val tint = if (isOn) palette.accentGreen else palette.inkMuted
    val bg = if (isOn) {
        palette.accentGreen.copy(alpha = if (palette.isDark) 0.16f else 0.11f)
    } else {
        palette.sunken
    }
    val description = stringResource(R.string.cd_crew_follow_phone)
    Box(
        modifier = Modifier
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
                    if (isOn) Modifier.border(1.dp, palette.accentGreen.copy(alpha = 0.30f), PaperShapes.Pill)
                    else Modifier
                )
                .defaultMinSize(minHeight = 32.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Outlined.Explore, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.crew_follow_phone),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (isOn) FontWeight.SemiBold else FontWeight.Medium
                ),
                color = tint
            )
        }
    }
}

@Immutable
private class RadarMember(
    val pin: CrewMemberPin,
    val vector: CrewRelativeVector,
    val color: Color,
    val isUrgent: Boolean
)

/** What sits in the middle of the radar. */
@Immutable
private sealed interface RadarCenterMark {
    /** Us; hollow while our position stays on this device. */
    class Self(val color: Color, val isShared: Boolean) : RadarCenterMark
    class Member(val pin: CrewMemberPin, val color: Color, val isUrgent: Boolean) : RadarCenterMark
    data object Middle : RadarCenterMark
}

/**
 * Centered on [centerMark]. North is up, or, while [heading] is known, the direction the phone
 * points to. Geographic, so it is not mirrored in right-to-left layouts.
 */
@Composable
private fun RadarCanvas(
    members: List<RadarMember>,
    scaleMeters: Double,
    centerMark: RadarCenterMark,
    heading: () -> Float?,
    modifier: Modifier
) {
    val palette = LocalPaperPalette.current
    val radarAccent = palette.accentGreen
    val urgentAccent = palette.accentRed
    val textMeasurer = rememberTextMeasurer()
    val cardinals = listOf(
        stringResource(R.string.crew_direction_n) to 0,
        stringResource(R.string.crew_direction_e) to 90,
        stringResource(R.string.crew_direction_s) to 180,
        stringResource(R.string.crew_direction_w) to 270
    )
    val ringLabels = (1..3).map { formatDistance(scaleMeters * it / 3) }
    // Where labels went last time, so that they stay put while the radar turns. Plain objects:
    // updating them while drawing must not redraw.
    val labelSlots = remember { HashMap<String, RadarLabelSlot>() }
    val ringLabelAngle = remember { floatArrayOf(Float.NaN) }
    val nameLabelStyle = MaterialTheme.typography.labelSmall
    Canvas(modifier = modifier) {
        val turn = heading() ?: 0f
        val center = Offset(size.width / 2, size.height / 2)
        val radius = size.minDimension / 2 - 22.dp.toPx()
        fun at(bearing: Float, distance: Float): Offset {
            val angle = Math.toRadians((bearing - turn).toDouble())
            return Offset(
                center.x + (sin(angle) * distance).toFloat(),
                center.y - (cos(angle) * distance).toFloat()
            )
        }

        drawCircle(radarAccent.copy(alpha = if (palette.isDark) 0.08f else 0.05f), radius, center)
        // A soft sweep, fixed to the screen: the way the phone points is always up.
        rotate(-35f, center) {
            drawCircle(
                Brush.sweepGradient(
                    0f to Color.Transparent,
                    0.86f to Color.Transparent,
                    1f to radarAccent.copy(alpha = if (palette.isDark) 0.22f else 0.16f),
                    center = center
                ),
                radius,
                center
            )
        }
        for (ring in 1..3) {
            drawCircle(
                radarAccent.copy(alpha = if (ring == 3) 0.30f else 0.16f),
                radius * ring / 3f,
                center,
                style = Stroke(1.dp.toPx())
            )
        }
        for (degrees in 0 until 360 step 15) {
            val isMajor = degrees % 90 == 0
            drawLine(
                radarAccent.copy(alpha = if (isMajor) 0.6f else 0.25f),
                at(degrees.toFloat(), radius - (if (isMajor) 9.dp else 4.dp).toPx()),
                at(degrees.toFloat(), radius),
                1.dp.toPx()
            )
        }
        cardinals.forEachIndexed { index, (label, degrees) ->
            val text = textMeasurer.measure(
                label,
                TextStyle(
                    fontFamily = BitchatFontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (index == 0) radarAccent else palette.inkFaint
                )
            )
            val point = at(degrees.toFloat(), radius + 12.dp.toPx())
            drawText(
                text,
                topLeft = Offset(point.x - text.size.width / 2, point.y - text.size.height / 2)
            )
        }
        val disc = 13.dp.toPx()
        val gap = 3.dp.toPx()
        val bounds = Rect(Offset.Zero, size)

        // Everything with a place on the radar; the member at the center, if any, comes last.
        class Marker(
            val pin: CrewMemberPin,
            val color: Color,
            val isUrgent: Boolean,
            val point: Offset,
            val distance: Float
        ) {
            // Labels clear an urgent member's ring, not only its disc.
            val reach: Float get() = if (isUrgent) disc * 1.55f else disc + 2.dp.toPx()
        }
        val markers = members.map { member ->
            val distance = (member.vector.distanceMeters / scaleMeters).coerceAtMost(1.0) * radius
            Marker(
                member.pin,
                member.color,
                member.isUrgent,
                at(member.vector.bearingDegrees.toFloat(), distance.toFloat()),
                distance.toFloat()
            )
        } + listOfNotNull(
            (centerMark as? RadarCenterMark.Member)?.let { Marker(it.pin, it.color, it.isUrgent, center, 0f) }
        )
        val obstacles = markers.map { RadarObstacle(it.point, it.reach) } + listOfNotNull(
            when (centerMark) {
                is RadarCenterMark.Self -> RadarObstacle(center, 14.dp.toPx())
                RadarCenterMark.Middle -> RadarObstacle(center, 9.dp.toPx())
                is RadarCenterMark.Member -> null
            }
        ) + cardinals.map { (_, degrees) ->
            // The compass letters turn with the radar.
            RadarObstacle(at(degrees.toFloat(), radius + 12.dp.toPx()), 8.dp.toPx())
        }

        // Urgent names first, then from the crowded middle outwards.
        val labelOrder = markers.indices.sortedWith(
            compareByDescending<Int> { markers[it].isUrgent }.thenBy { markers[it].distance }
        )
        val nameTexts = markers.map { marker ->
            textMeasurer.measure(
                marker.pin.nickname.take(12),
                nameLabelStyle.copy(
                    fontWeight = if (marker.isUrgent) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (marker.isUrgent) urgentAccent else palette.ink
                ),
                maxLines = 1
            )
        }
        val placements = CrewRadarLayout.placeLabels(
            labels = labelOrder.map { index ->
                val text = nameTexts[index]
                RadarLabel(
                    markers[index].point,
                    markers[index].reach,
                    Size(text.size.width.toFloat(), text.size.height.toFloat())
                )
            },
            obstacles = obstacles,
            bounds = bounds,
            gap = gap,
            previous = labelOrder.map { labelSlots[markers[it].pin.fingerprint] }
        )
        labelSlots.clear()
        labelOrder.forEachIndexed { order, index ->
            labelSlots[markers[index].pin.fingerprint] = placements[order].first
        }

        val ringTexts = ringLabels.map {
            textMeasurer.measure(
                it,
                TextStyle(fontFamily = BitchatFontFamily, fontSize = 9.sp, color = palette.inkFaint)
            )
        }
        fun ringRects(angle: Float) = ringTexts.mapIndexed { index, text ->
            CrewRadarLayout.ringLabelRect(
                center,
                radius * (index + 1) / 3f,
                angle,
                Size(text.size.width.toFloat(), text.size.height.toFloat()),
                gap
            )
        }
        // Fixed to the screen, on the diagonal that is clearest of members.
        val ringAngle = CrewRadarLayout.ringLabelAngle(
            ::ringRects,
            obstacles,
            placements.map { it.second },
            bounds,
            ringLabelAngle[0].takeIf { !it.isNaN() }
        )
        ringLabelAngle[0] = ringAngle
        ringRects(ringAngle).forEachIndexed { index, rect -> drawText(ringTexts[index], topLeft = rect.topLeft) }

        when (centerMark) {
            is RadarCenterMark.Self -> {
                drawCircle(centerMark.color.copy(alpha = 0.22f), 14.dp.toPx(), center)
                if (centerMark.isShared) {
                    drawCircle(centerMark.color, 6.dp.toPx(), center)
                } else {
                    drawCircle(palette.card, 6.dp.toPx(), center)
                    drawCircle(centerMark.color, 6.dp.toPx(), center, style = Stroke(2.5.dp.toPx()))
                }
            }
            is RadarCenterMark.Member -> Unit
            RadarCenterMark.Middle -> {
                val arm = 7.dp.toPx()
                val tint = radarAccent.copy(alpha = 0.7f)
                drawLine(tint, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), 1.5.dp.toPx())
                drawLine(tint, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), 1.5.dp.toPx())
            }
        }
        // The member at the center last, on top, so that it stays readable when someone is close.
        markers.forEach { marker ->
            val fill = if (marker.isUrgent) urgentAccent else marker.color
            val initialColor = when {
                marker.isUrgent -> palette.onAccentRed
                palette.isDark -> palette.onInk
                else -> Color.White
            }
            if (marker.isUrgent) {
                drawCircle(urgentAccent.copy(alpha = 0.18f), disc * 2.1f, marker.point)
                drawCircle(urgentAccent.copy(alpha = 0.35f), disc * 1.55f, marker.point)
            }
            drawCircle(palette.card, disc + 2.dp.toPx(), marker.point)
            drawCircle(fill, disc, marker.point)
            val initial = textMeasurer.measure(
                marker.pin.nickname.trim().firstOrNull()?.uppercase() ?: "#",
                TextStyle(
                    fontFamily = BitchatFontFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = initialColor
                )
            )
            drawText(
                initial,
                topLeft = Offset(
                    marker.point.x - initial.size.width / 2,
                    marker.point.y - initial.size.height / 2
                )
            )
        }
        // Names on top of every marker.
        labelOrder.forEachIndexed { order, index ->
            drawText(nameTexts[index], topLeft = placements[order].second.topLeft)
        }
    }
}

/** The outer ring: a round distance a little beyond the farthest member. */
internal fun radarScaleMeters(farthestMeters: Double): Double =
    RADAR_SCALES_METERS.firstOrNull { it >= farthestMeters * 1.1 } ?: RADAR_SCALES_METERS.last()

private val RADAR_SCALES_METERS = listOf(
    50.0, 100.0, 250.0, 500.0, 1_000.0, 2_500.0, 5_000.0, 10_000.0, 25_000.0, 50_000.0,
    100_000.0, 250_000.0, 500_000.0, 1_000_000.0, 2_500_000.0, 5_000_000.0, 10_000_000.0,
    20_100_000.0
)

// Members

@Composable
private fun MemberRow(
    pin: CrewMemberPin,
    isSelf: Boolean,
    center: CrewRadarCenter?,
    nowMs: Long,
    heading: () -> Float?
) {
    val palette = LocalPaperPalette.current
    val checkIn = pin.checkIn
    val isUrgent = checkIn?.value?.status?.isUrgent == true
    val location = pin.location?.value
    val centerMember = (center as? CrewRadarCenter.Member)?.pin
    val isCenter = centerMember?.fingerprint == pin.fingerprint
    // From us with a direction, or from the member at the center without one.
    val vector = if (
        !isSelf && !isCenter && location != null &&
        (center is CrewRadarCenter.Self || center is CrewRadarCenter.Member)
    ) {
        center.vectorTo(location)
    } else {
        null
    }
    val fromName = centerMember?.nickname
    val name = if (isSelf) stringResource(R.string.group_you, pin.nickname) else pin.nickname
    val accuracy = location?.accuracyMeters?.takeIf { it in 1 until 0xFFFF }
        ?.let { stringResource(R.string.crew_accuracy, formatDistance(it.toDouble())) }
    val battery = pin.batteryPercent?.let { stringResource(R.string.crew_battery, it) }
    val statusLine = if (checkIn != null) {
        stringResource(
            R.string.crew_member_check_in,
            "${checkIn.value.status.emoji} ${stringResource(statusLabel(checkIn.value.status))}",
            relativeTime(checkIn.sentAtMs, nowMs)
        )
    } else {
        pin.location?.let { stringResource(R.string.crew_member_pin_age, relativeTime(it.sentAtMs, nowMs)) }
    }
    val secondLine = listOfNotNull(statusLine, battery).joinToString(" · ")
    val trailing = when {
        vector != null -> null
        isSelf -> accuracy
        isCenter -> stringResource(R.string.crew_member_is_center)
        location != null -> stringResource(R.string.crew_member_no_reference)
        else -> stringResource(R.string.crew_member_no_pin)
    }
    val description = listOfNotNull(
        vector?.let {
            if (fromName != null) {
                stringResource(R.string.cd_crew_member_from, name, formatDistance(it.distanceMeters), fromName)
            } else {
                stringResource(
                    R.string.cd_crew_radar_member,
                    name,
                    formatDistance(it.distanceMeters),
                    stringResource(it.cardinal.labels().spoken)
                )
            }
        } ?: name,
        trailing.takeIf { vector == null && !isSelf },
        statusLine,
        pin.batteryPercent?.let { stringResource(R.string.cd_crew_battery, it) }
    ).joinToString(", ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (isUrgent) palette.accentRed.copy(alpha = if (palette.isDark) 0.10f else 0.06f)
                else Color.Transparent
            )
            .defaultMinSize(minHeight = 64.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 10.dp)
            .clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically
    ) {
        MemberAvatar(pin, isSelf)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (secondLine.isNotEmpty()) {
                Text(
                    text = secondLine,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = if (isUrgent) FontWeight.SemiBold else FontWeight.Normal
                    ),
                    color = if (isUrgent) palette.accentRed else palette.inkMuted
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        if (vector != null && fromName != null) {
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = formatDistance(vector.distanceMeters),
                    style = PaperType.monoValue.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                Text(
                    text = stringResource(R.string.crew_member_from, fromName),
                    style = PaperType.monoValue.copy(fontSize = 11.sp),
                    color = palette.inkFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 96.dp)
                )
            }
        } else if (vector != null) {
            Column(horizontalAlignment = Alignment.End) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BearingArrow(
                        vector,
                        if (isUrgent) palette.accentRed else memberColor(pin, isSelf = false),
                        15.dp,
                        heading
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = formatDistance(vector.distanceMeters),
                        style = PaperType.monoValue.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                        color = palette.ink
                    )
                }
                MonoLabel(text = stringResource(vector.cardinal.labels().short), color = palette.inkFaint)
            }
        } else if (trailing != null) {
            MonoLabel(text = trailing, color = palette.inkFaint)
        }
    }
}

// Our live location

/**
 * Our live location. While sharing works it is one slim bar, so that the radar follows right
 * after it; otherwise it is a card with the duration to pick and whatever keeps sharing from
 * working.
 */
@Composable
private fun ShareControl(state: CrewRadarState, actions: CrewRadarActions) {
    val share = state.share
    Column(modifier = Modifier.animateContentSize()) {
        if (share != null && state.blocker == CrewLocationBlocker.NONE) {
            LiveShareBar(share, state, actions)
        } else {
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                ShareCard(state, actions)
            }
        }
    }
}

/** What sharing is doing right now, and whether that is a problem the user should see. */
@Composable
private fun shareStatus(state: CrewRadarState): Pair<String, Boolean> = when {
    state.share == null -> stringResource(
        R.string.crew_share_off_hint,
        seconds(CrewPinSharer.UPDATE_INTERVAL_MS)
    ) to false
    else -> when (state.shareHealth) {
        CrewShareHealth.IDLE, CrewShareHealth.LOCATING ->
            stringResource(R.string.crew_share_locating) to false
        CrewShareHealth.LIVE -> stringResource(R.string.crew_share_live) to false
        CrewShareHealth.NO_FIX -> stringResource(R.string.crew_share_no_fix) to true
        CrewShareHealth.UNAVAILABLE -> stringResource(R.string.crew_share_unavailable) to true
        CrewShareHealth.NOT_SENT -> stringResource(R.string.crew_share_not_sent) to true
    }
}

@Composable
private fun LiveShareBar(share: CrewShare, state: CrewRadarState, actions: CrewRadarActions) {
    val palette = LocalPaperPalette.current
    val (status, isProblem) = shareStatus(state)
    val tint = if (isProblem) palette.accentRed else palette.accentGreen
    val switchDescription = stringResource(R.string.crew_share_title)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(PaperShapes.Pill)
            .background(tint.copy(alpha = if (palette.isDark) 0.14f else 0.10f))
            .border(1.dp, tint.copy(alpha = if (palette.isDark) 0.34f else 0.24f), PaperShapes.Pill)
            .defaultMinSize(minHeight = 52.dp)
            .padding(start = 16.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (!isProblem) {
                PaperDot(color = tint, size = 7.dp)
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = status,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = tint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
            Spacer(modifier = Modifier.width(8.dp))
            DurationChip(share, state.nowMs, actions.onDurationChange)
        }
        Spacer(modifier = Modifier.width(8.dp))
        PaperSwitch(
            checked = true,
            onCheckedChange = actions.onSharingChange,
            modifier = Modifier.semantics { contentDescription = switchDescription }
        )
    }
}

/** The time left on the running share; picking a duration starts it again from now. */
@Composable
private fun DurationChip(share: CrewShare, nowMs: Long, onSelect: (CrewShareDuration) -> Unit) {
    val palette = LocalPaperPalette.current
    var isOpen by remember { mutableStateOf(false) }
    val left = timeLeft(share, nowMs)
    val description = stringResource(R.string.cd_crew_share_duration, left)
    Box(contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(PaperShapes.Pill)
                .clickable { isOpen = true }
                .clearAndSetSemantics {
                    contentDescription = description
                    role = Role.DropdownList
                    onClick { isOpen = true; true }
                },
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier
                    .paperSurface(
                        palette = palette,
                        shape = PaperShapes.Pill,
                        color = palette.card,
                        elevation = PaperElevation.Flat
                    )
                    .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = left,
                    style = PaperType.monoValue,
                    color = palette.ink,
                    maxLines = 1
                )
                Icon(
                    Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                    tint = palette.inkFaint,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        PaperDropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            MonoLabel(
                text = stringResource(R.string.crew_share_for),
                color = palette.inkFaint,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
            CrewShareDuration.entries.forEach { duration ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(duration.label()),
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.ink
                        )
                    },
                    trailingIcon = if (duration == share.duration) {
                        { Icon(Icons.Filled.Check, contentDescription = null, tint = palette.accentGreen) }
                    } else {
                        null
                    },
                    onClick = {
                        isOpen = false
                        onSelect(duration)
                    }
                )
            }
        }
    }
}

@Composable
private fun ShareCard(state: CrewRadarState, actions: CrewRadarActions) {
    val palette = LocalPaperPalette.current
    val (status, isProblem) = shareStatus(state)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = state.isSharing,
                role = Role.Switch,
                onValueChange = actions.onSharingChange
            )
            .defaultMinSize(minHeight = 64.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PaperRowIcon(
            icon = Icons.Outlined.ShareLocation,
            tint = if (state.isSharing) palette.accentGreen else palette.inkMuted
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.crew_share_title),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = if (state.isSharing) palette.accentGreen else palette.ink
            )
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = if (isProblem) palette.accentRed else palette.inkMuted,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        PaperSwitch(checked = state.isSharing, onCheckedChange = null)
    }
    if (state.blocker != CrewLocationBlocker.NONE) {
        PaperDivider()
        BlockerRow(state.blocker, actions.onResolveBlocker)
    }
    Column(
        modifier = Modifier.padding(
            start = PaperSpacing.Card,
            end = PaperSpacing.Card,
            bottom = 14.dp
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        DurationPicker(state.duration, actions.onDurationChange)
        Text(
            text = stringResource(
                R.string.crew_share_note,
                minutes(CrewPinSharer.PIN_TTL_SECONDS * 1000L)
            ),
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkFaint
        )
    }
}

@Composable
private fun timeLeft(share: CrewShare, nowMs: Long): String {
    val untilMs = share.untilMs ?: return stringResource(CrewShareDuration.UNTIL_STOPPED.label())
    val leftMs = (untilMs - nowMs).coerceAtLeast(0)
    return if (leftMs >= 2 * DateUtils.HOUR_IN_MILLIS) {
        val hours = (leftMs / DateUtils.HOUR_IN_MILLIS).toInt()
        pluralStringResource(R.plurals.crew_hours_left, hours, hours)
    } else {
        val minutes = ((leftMs + DateUtils.MINUTE_IN_MILLIS - 1) / DateUtils.MINUTE_IN_MILLIS)
            .toInt().coerceAtLeast(1)
        pluralStringResource(R.plurals.crew_minutes_left, minutes, minutes)
    }
}

@Composable
private fun DurationPicker(selected: CrewShareDuration, onSelect: (CrewShareDuration) -> Unit) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectableGroup()
            .background(palette.segmentedTrack, PaperShapes.Pill)
            .then(
                if (palette.useCardHairline) Modifier.border(1.dp, palette.hairline, PaperShapes.Pill) else Modifier
            )
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        CrewShareDuration.entries.forEach { duration ->
            val isSelected = duration == selected
            val contentColor by animateColorAsState(
                targetValue = if (isSelected) palette.onSegmentedThumb else palette.inkMuted,
                animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                label = "durationLabel"
            )
            Box(
                modifier = Modifier
                    .weight(if (duration == CrewShareDuration.UNTIL_STOPPED) 1.55f else 1f)
                    .height(40.dp)
                    .then(
                        if (isSelected) {
                            Modifier.paperSurface(
                                palette,
                                PaperShapes.Pill,
                                palette.segmentedThumb,
                                PaperElevation.Raised
                            )
                        } else {
                            Modifier.clip(PaperShapes.Pill)
                        }
                    )
                    .selectable(
                        selected = isSelected,
                        role = Role.RadioButton,
                        onClick = { onSelect(duration) }
                    )
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(duration.label()),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@StringRes
private fun CrewShareDuration.label(): Int = when (this) {
    CrewShareDuration.TEN_MINUTES -> R.string.crew_share_duration_10_min
    CrewShareDuration.ONE_HOUR -> R.string.crew_share_duration_1_h
    CrewShareDuration.EIGHT_HOURS -> R.string.crew_share_duration_8_h
    CrewShareDuration.UNTIL_STOPPED -> R.string.crew_share_duration_until_stopped
}

@Composable
private fun BlockerRow(blocker: CrewLocationBlocker, onResolve: () -> Unit) {
    val palette = LocalPaperPalette.current
    val (message, action) = when (blocker) {
        CrewLocationBlocker.NEEDS_PERMISSION -> R.string.crew_location_needed to R.string.crew_allow
        CrewLocationBlocker.PERMISSION_BLOCKED ->
            R.string.crew_location_permission_blocked to R.string.crew_open_settings
        CrewLocationBlocker.SYSTEM_OFF -> R.string.crew_location_system_off to R.string.crew_open_settings
        CrewLocationBlocker.NONE -> return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PaperSpacing.Card, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(message),
            style = MaterialTheme.typography.bodySmall,
            color = palette.accentRed,
            modifier = Modifier
                .weight(1f)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
        PaperButton(
            text = stringResource(action),
            onClick = onResolve,
            style = PaperButtonStyle.Tonal,
            compact = true
        )
    }
}

// Check-ins

private val PickerStatuses = listOf(
    CrewCheckInStatus.SAFE,
    CrewCheckInStatus.MOVING,
    CrewCheckInStatus.AT_MEETUP,
    CrewCheckInStatus.NEED_HELP
)

@Composable
private fun CheckInSection(
    lastCheckIn: CrewCheckInOutcome?,
    onCheckIn: (CrewCheckInStatus) -> Unit
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        PickerStatuses.forEach { status ->
            val isLast = lastCheckIn?.isSent == true && lastCheckIn.status == status
            val tint = when {
                status.isUrgent -> palette.accentRed
                isLast -> palette.accentGreen
                else -> palette.ink
            }
            val bg = when {
                isLast -> palette.accentGreen.copy(alpha = if (palette.isDark) 0.16f else 0.12f)
                status.isUrgent -> palette.accentRed.copy(alpha = if (palette.isDark) 0.14f else 0.08f)
                else -> palette.sunken.copy(alpha = if (palette.isDark) 0.5f else 0.55f)
            }
            val borderColor = when {
                isLast -> palette.accentGreen.copy(alpha = 0.35f)
                status.isUrgent -> palette.accentRed.copy(alpha = 0.28f)
                else -> Color.Transparent
            }
            val tileShape = RoundedCornerShape(12.dp)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(tileShape)
                    .background(bg)
                    .then(
                        if (borderColor != Color.Transparent) Modifier.border(1.dp, borderColor, tileShape)
                        else Modifier
                    )
                    .clickable(role = Role.Button) { onCheckIn(status) }
                    .defaultMinSize(minHeight = 68.dp)
                    .padding(horizontal = 4.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
            ) {
                // The emoji is decoration: TalkBack reads the label alone.
                Text(status.emoji, fontSize = 20.sp, modifier = Modifier.clearAndSetSemantics { })
                Text(
                    text = stringResource(statusLabel(status)),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = if (isLast || status.isUrgent) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = tint,
                    textAlign = TextAlign.Center,
                    maxLines = 2
                )
            }
        }
    }
}

@Composable
private fun CheckInNotes(isSharing: Boolean, lastCheckIn: CrewCheckInOutcome?) {
    val palette = LocalPaperPalette.current
    Column(
        modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        lastCheckIn?.let { outcome ->
            Text(
                text = if (outcome.isSent) {
                    stringResource(
                        R.string.crew_check_in_sent,
                        "${outcome.status.emoji} ${stringResource(statusLabel(outcome.status))}"
                    )
                } else {
                    stringResource(R.string.crew_check_in_failed)
                },
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = if (outcome.isSent) palette.accentGreen else palette.accentRed,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        Text(
            text = stringResource(
                if (isSharing) R.string.crew_check_in_hint_with_pin else R.string.crew_check_in_hint
            ),
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkFaint
        )
    }
}

@StringRes
internal fun statusLabel(status: CrewCheckInStatus): Int = when (status) {
    CrewCheckInStatus.SAFE -> R.string.crew_status_safe
    CrewCheckInStatus.MOVING -> R.string.crew_status_moving
    CrewCheckInStatus.AT_MEETUP -> R.string.crew_status_at_meetup
    CrewCheckInStatus.NEED_HELP -> R.string.crew_status_need_help
    CrewCheckInStatus.SOS -> R.string.crew_status_sos
}

@Composable
private fun PrivacyFooter() {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Outlined.Lock,
            contentDescription = null,
            tint = palette.inkFaint,
            modifier = Modifier.size(13.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = stringResource(R.string.crew_privacy_footer),
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkFaint
        )
    }
}

// Formatting

@Composable
private fun formatDistance(meters: Double): String =
    if (meters < 1000) {
        stringResource(R.string.crew_distance_meters, meters.roundToInt())
    } else {
        val kilometers = NumberFormat.getNumberInstance().apply {
            maximumFractionDigits = if (meters < 10_000) 1 else 0
        }.format(meters / 1000)
        stringResource(R.string.crew_distance_kilometers, kilometers)
    }

@Composable
private fun relativeTime(timeMs: Long, nowMs: Long): String =
    if (nowMs - timeMs < DateUtils.MINUTE_IN_MILLIS) {
        stringResource(R.string.crew_just_now)
    } else {
        DateUtils.getRelativeTimeSpanString(
            timeMs, nowMs, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE
        ).toString()
    }

/** How a direction is written next to a distance, and how TalkBack says it. */
private class CardinalLabels(@StringRes val short: Int, @StringRes val spoken: Int)

private fun CrewCardinal.labels(): CardinalLabels = when (this) {
    CrewCardinal.N -> CardinalLabels(R.string.crew_direction_n, R.string.cd_crew_direction_n)
    CrewCardinal.NE -> CardinalLabels(R.string.crew_direction_ne, R.string.cd_crew_direction_ne)
    CrewCardinal.E -> CardinalLabels(R.string.crew_direction_e, R.string.cd_crew_direction_e)
    CrewCardinal.SE -> CardinalLabels(R.string.crew_direction_se, R.string.cd_crew_direction_se)
    CrewCardinal.S -> CardinalLabels(R.string.crew_direction_s, R.string.cd_crew_direction_s)
    CrewCardinal.SW -> CardinalLabels(R.string.crew_direction_sw, R.string.cd_crew_direction_sw)
    CrewCardinal.W -> CardinalLabels(R.string.crew_direction_w, R.string.cd_crew_direction_w)
    CrewCardinal.NW -> CardinalLabels(R.string.crew_direction_nw, R.string.cd_crew_direction_nw)
}

@Composable
private fun minutes(durationMs: Long): String {
    val count = (durationMs / DateUtils.MINUTE_IN_MILLIS).toInt()
    return pluralStringResource(R.plurals.crew_duration_minutes, count, count)
}

@Composable
private fun seconds(durationMs: Long): String {
    val count = (durationMs / DateUtils.SECOND_IN_MILLIS).toInt()
    return pluralStringResource(R.plurals.crew_duration_seconds, count, count)
}

/** The current time, advancing while the sheet is shown so that ages and expiries stay true. */
@Composable
private fun rememberClock(): Long {
    val nowMs by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(CLOCK_TICK_MS)
            value = System.currentTimeMillis()
        }
    }
    return nowMs
}

private const val CLOCK_TICK_MS = 5_000L
