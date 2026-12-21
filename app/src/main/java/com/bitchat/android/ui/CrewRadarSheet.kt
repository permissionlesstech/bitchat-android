package com.bitchat.android.ui

import android.app.Application
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.automirrored.outlined.DirectionsWalk
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.ShareLocation
import androidx.compose.material.icons.outlined.Support
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.semantics.selected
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
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.colorForPeer
import java.text.NumberFormat
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay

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
                onClose = onDismiss,
                modifier = Modifier.padding(top = 6.dp)
            )
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 28.dp)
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
    // Line heights are set, or the top bar's title style would push the two lines apart.
    Column(
        modifier = Modifier.padding(start = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = stringResource(R.string.crew_radar_title),
            fontFamily = BitchatFontFamily,
            fontSize = 18.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
        // Separate texts, so that the name keeps its "#" in front in right-to-left layouts.
        Row {
            Text(
                text = "#$groupName",
                fontFamily = BitchatFontFamily,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Text(
                text = " · " +
                    pluralStringResource(R.plurals.crew_member_count, memberCount, memberCount),
                fontFamily = BitchatFontFamily,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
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
        Spacer(modifier = Modifier.height(12.dp))
        CrewCard {
            RadarSection(state, center, others, actions, turning)
        }
    }
    item(key = "crew") {
        CrewLabel(stringResource(R.string.crew_members))
        CrewCard {
            OwnRow(
                pin = state.pins.firstOrNull { it.fingerprint == state.myFingerprint },
                lastCheckIn = state.lastCheckIn,
                nowMs = state.nowMs,
                onCheckIn = actions.onCheckIn
            )
            rosterOrder(others, rosterCenter).forEachIndexed { index, pin ->
                HorizontalDivider(
                    modifier = Modifier.padding(start = if (index == 0) 0.dp else MemberTextInset),
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                MemberRow(pin, rosterCenter, state.nowMs, turning)
            }
        }
        TertiaryText(
            stringResource(
                if (state.isSharing) R.string.crew_check_in_hint_with_pin
                else R.string.crew_check_in_hint
            ),
            modifier = Modifier.padding(
                start = SheetHorizontalPadding + 14.dp,
                end = SheetHorizontalPadding,
                top = 8.dp
            )
        )
    }
    item(key = "footer") {
        PrivacyFooter()
    }
}

/** Urgent members first, then everyone else from nearest to farthest from the radar's center. */
private fun rosterOrder(
    pins: List<CrewMemberPin>,
    center: CrewRadarCenter?
): List<CrewMemberPin> = pins.sortedWith(
    compareByDescending<CrewMemberPin> { it.checkIn?.value?.status?.isUrgent == true }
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

@Composable
private fun CrewLabel(text: String) {
    SheetSectionLabel(text, modifier = Modifier.semantics { heading() })
}

@Composable
private fun CrewCard(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SheetHorizontalPadding),
        color = MaterialTheme.colorScheme.surface,
        shape = AboutCardShape
    ) {
        Column { content() }
    }
}

/** The colour of a member everywhere in the app; ours is the self accent. */
@Composable
private fun memberColor(pin: CrewMemberPin, isSelf: Boolean): Color {
    val palette = LocalBitchatPalette.current
    return if (isSelf) palette.accentOrange else colorForPeer(PeerIdentity.mesh(pin.fingerprint), palette)
}

@Composable
private fun MemberAvatar(pin: CrewMemberPin) {
    PeerAvatar(name = pin.nickname, color = memberColor(pin, isSelf = false))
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
    val colors = MaterialTheme.colorScheme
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
        pin.location?.let { relativeTime(it.sentAtMs, nowMs) }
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
            .padding(start = SheetHorizontalPadding, end = SheetHorizontalPadding, top = 12.dp)
            .fillMaxWidth()
            .clip(AboutCardShape)
            .background(colors.error.copy(alpha = 0.08f))
            .border(1.dp, colors.error.copy(alpha = 0.35f), AboutCardShape)
            .padding(16.dp)
            .clearAndSetSemantics {
                contentDescription = description
                liveRegion = LiveRegionMode.Assertive
            }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MemberAvatar(pin)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontFamily = BitchatFontFamily,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.error
                )
                SecondaryText(meta)
            }
        }
        if (vector == null && location != null) {
            Spacer(modifier = Modifier.height(10.dp))
            TertiaryText(stringResource(R.string.crew_alert_share_to_see))
        }
        if (vector != null) {
            Spacer(modifier = Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                BearingArrow(vector, colors.error, 30.dp, heading)
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = distance!!,
                    fontFamily = BitchatFontFamily,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    SecondaryText(direction!!)
                    if (detail.isNotEmpty()) TertiaryText(detail)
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
    val centerPin = (center as? CrewRadarCenter.Member)?.pin
    val around = others.mapNotNull { pin ->
        pin.location?.value?.takeIf { pin.fingerprint != centerPin?.fingerprint }?.let { pin to it }
    }
    if (center == null || around.isEmpty()) {
        // The switch to start sharing sits right above.
        Column(modifier = Modifier.padding(SheetRowHorizontal)) {
            SecondaryText(
                when {
                    centerPin != null -> stringResource(R.string.crew_radar_one_pin, centerPin.nickname)
                    // Our own position is in, but nobody else's yet.
                    center != null -> stringResource(R.string.crew_radar_no_other_pins)
                    else -> stringResource(R.string.crew_radar_no_pins)
                }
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
    val palette = LocalBitchatPalette.current
    val mark = when (center) {
        is CrewRadarCenter.Self -> RadarCenterMark.Self(palette.accentOrange, center.isShared)
        is CrewRadarCenter.Member -> RadarCenterMark.Member(
            center.pin,
            memberColor(center.pin, isSelf = false),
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
                    targets = vectors.map { it.target(scaleMeters, MaterialTheme.colorScheme.error) },
                    color = MaterialTheme.colorScheme.primary,
                    heading = heading,
                    modifier = Modifier.fillMaxSize()
                )
                RadarCanvas(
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
                fontFamily = BitchatFontFamily,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = SheetRowHorizontal)
                    .clearAndSetSemantics { }
            )
        }
    }
}

@Composable
private fun CompassChip(isOn: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val tint = if (isOn) colors.primary else palette.textTertiary
    val description = stringResource(R.string.cd_crew_compass)
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(50))
            .toggleable(value = isOn, role = Role.Switch, onValueChange = onChange)
            .clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(if (isOn) colors.primary.copy(alpha = 0.12f) else palette.inputButton)
                .defaultMinSize(minHeight = 32.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Outlined.Explore, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.crew_compass),
                fontFamily = BitchatFontFamily,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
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
) {
    /** How far out it is drawn, `1` being the outer ring. */
    fun fraction(scaleMeters: Double): Float =
        (vector.distanceMeters / scaleMeters).coerceAtMost(1.0).toFloat()

    fun target(scaleMeters: Double, urgentColor: Color) = RadarTarget(
        id = pin.fingerprint,
        bearing = vector.bearingDegrees.toFloat(),
        fraction = fraction(scaleMeters),
        color = if (isUrgent) urgentColor else color
    )
}

internal val CrewRadarMarkerRadius = 13.dp

/** The outer ring, leaving room around it for the compass letters. */
internal fun DrawScope.crewRadarRadius(): Float = size.minDimension / 2 - 22.dp.toPx()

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
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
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
    Canvas(modifier = modifier) {
        val turn = heading() ?: 0f
        val center = Offset(size.width / 2, size.height / 2)
        val radius = crewRadarRadius()
        fun at(bearing: Float, distance: Float): Offset {
            val angle = Math.toRadians((bearing - turn).toDouble())
            return Offset(
                center.x + (sin(angle) * distance).toFloat(),
                center.y - (cos(angle) * distance).toFloat()
            )
        }

        drawCircle(colors.primary.copy(alpha = 0.05f), radius, center)
        for (ring in 1..3) {
            drawCircle(
                colors.primary.copy(alpha = if (ring == 3) 0.28f else 0.14f),
                radius * ring / 3f,
                center,
                style = Stroke(1.dp.toPx())
            )
        }
        for (degrees in 0 until 360 step 15) {
            val isMajor = degrees % 90 == 0
            drawLine(
                colors.primary.copy(alpha = if (isMajor) 0.6f else 0.25f),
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
                    color = if (index == 0) colors.primary else palette.textTertiary
                )
            )
            val point = at(degrees.toFloat(), radius + 12.dp.toPx())
            drawText(
                text,
                topLeft = Offset(point.x - text.size.width / 2, point.y - text.size.height / 2)
            )
        }
        val disc = CrewRadarMarkerRadius.toPx()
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
            val distance = member.fraction(scaleMeters) * radius
            Marker(
                member.pin,
                member.color,
                member.isUrgent,
                at(member.vector.bearingDegrees.toFloat(), distance),
                distance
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
                TextStyle(
                    fontFamily = BitchatFontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (marker.isUrgent) colors.error else colors.onSurface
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
                TextStyle(fontFamily = BitchatFontFamily, fontSize = 9.sp, color = palette.textTertiary)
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
                    drawCircle(colors.surface, 6.dp.toPx(), center)
                    drawCircle(centerMark.color, 6.dp.toPx(), center, style = Stroke(2.5.dp.toPx()))
                }
            }
            is RadarCenterMark.Member -> Unit
            RadarCenterMark.Middle -> {
                val arm = 7.dp.toPx()
                val tint = colors.primary.copy(alpha = 0.7f)
                drawLine(tint, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), 1.5.dp.toPx())
                drawLine(tint, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), 1.5.dp.toPx())
            }
        }
        // The member at the center last, on top, so that it stays readable when someone is close.
        markers.forEach { marker ->
            val fill = if (marker.isUrgent) colors.error else marker.color
            if (marker.isUrgent) {
                drawCircle(colors.error.copy(alpha = 0.18f), disc * 2.1f, marker.point)
                drawCircle(colors.error.copy(alpha = 0.35f), disc * 1.55f, marker.point)
            }
            drawCircle(colors.surface, disc + 2.dp.toPx(), marker.point)
            drawCircle(fill, disc, marker.point)
            val initial = textMeasurer.measure(
                marker.pin.nickname.trim().firstOrNull()?.uppercase() ?: "#",
                TextStyle(
                    fontFamily = BitchatFontFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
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

/** Where the names in the crew list start: past the padding, the avatar and its gutter. */
private val MemberTextInset = 66.dp

@Composable
private fun CrewRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .padding(start = 12.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/** A name with a status, or anything else worth knowing, beneath it. */
@Composable
private fun RowScope.CrewRowText(
    name: String,
    detail: String,
    status: CrewCheckInStatus?,
    isUrgent: Boolean
) {
    val colors = MaterialTheme.colorScheme
    val detailColor = if (isUrgent) colors.error else colors.onSurfaceVariant
    Spacer(modifier = Modifier.width(12.dp))
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = name,
            fontFamily = BitchatFontFamily,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Medium,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (detail.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (status != null) {
                    Icon(
                        statusIcon(status),
                        contentDescription = null,
                        tint = detailColor,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                }
                Text(
                    text = detail,
                    fontFamily = BitchatFontFamily,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = detailColor,
                    fontWeight = if (isUrgent) FontWeight.SemiBold else FontWeight.Normal
                )
            }
        }
    }
    Spacer(modifier = Modifier.width(8.dp))
}

/** Our own status and, right beneath it, the buttons that change it. */
@Composable
private fun OwnRow(
    pin: CrewMemberPin?,
    lastCheckIn: CrewCheckInOutcome?,
    nowMs: Long,
    onCheckIn: (CrewCheckInStatus) -> Unit
) {
    val hasFailed = lastCheckIn?.isSent == false
    val checkIn = pin?.checkIn
    val status = checkIn?.value?.status
    val detail = when {
        hasFailed -> stringResource(R.string.crew_check_in_failed)
        checkIn != null -> stringResource(
            R.string.crew_member_check_in,
            stringResource(statusLabel(checkIn.value.status)),
            relativeTime(checkIn.sentAtMs, nowMs)
        )
        else -> stringResource(R.string.crew_not_checked_in)
    }
    val isFresh = hasFailed || checkIn == null || nowMs - checkIn.sentAtMs < DateUtils.MINUTE_IN_MILLIS
    val name = stringResource(R.string.crew_you)
    CrewRow(
        modifier = Modifier.semantics(mergeDescendants = true) {
            // Says how a check-in went, but not its age every minute from then on.
            if (isFresh) liveRegion = LiveRegionMode.Polite
        }
    ) {
        PeerAvatar(
            name = name,
            color = LocalBitchatPalette.current.accentOrange,
            modifier = Modifier.clearAndSetSemantics { }
        )
        CrewRowText(name, detail, status.takeIf { !hasFailed }, hasFailed || status?.isUrgent == true)
        pin?.location?.value?.accuracyMeters?.takeIf { it in 1 until 0xFFFF }?.let {
            TertiaryText(stringResource(R.string.crew_accuracy, formatDistance(it.toDouble())))
        }
    }
    CheckInButtons(status, onCheckIn)
}

@Composable
private fun MemberRow(
    pin: CrewMemberPin,
    center: CrewRadarCenter?,
    nowMs: Long,
    heading: () -> Float?
) {
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val checkIn = pin.checkIn
    val status = checkIn?.value?.status
    val isUrgent = status?.isUrgent == true
    val location = pin.location?.value
    val centerMember = (center as? CrewRadarCenter.Member)?.pin
    val isCenter = centerMember?.fingerprint == pin.fingerprint
    // From us with a direction, or from the member at the center without one.
    val vector = if (
        !isCenter && location != null &&
        (center is CrewRadarCenter.Self || center is CrewRadarCenter.Member)
    ) {
        center.vectorTo(location)
    } else {
        null
    }
    val fromName = centerMember?.nickname
    val age = (checkIn?.sentAtMs ?: pin.location?.sentAtMs)?.let { relativeTime(it, nowMs) }
    val detail = listOfNotNull(status?.let { stringResource(statusLabel(it)) }, age).joinToString(" · ")
    val trailing = when {
        vector != null -> formatDistance(vector.distanceMeters)
        isCenter -> stringResource(R.string.crew_member_is_center)
        location != null -> stringResource(R.string.crew_member_no_reference)
        else -> stringResource(R.string.crew_member_no_pin)
    }
    val description = listOfNotNull(
        vector?.let {
            if (fromName != null) {
                stringResource(R.string.cd_crew_member_from, pin.nickname, trailing, fromName)
            } else {
                stringResource(
                    R.string.cd_crew_radar_member,
                    pin.nickname,
                    trailing,
                    stringResource(it.cardinal.labels().spoken)
                )
            }
        } ?: pin.nickname,
        trailing.takeIf { vector == null },
        detail,
        pin.batteryPercent?.let { stringResource(R.string.cd_crew_battery, it) }
    ).joinToString(", ")

    CrewRow(
        modifier = Modifier
            .background(if (isUrgent) colors.error.copy(alpha = 0.06f) else Color.Transparent)
            .clearAndSetSemantics { contentDescription = description }
    ) {
        MemberAvatar(pin)
        CrewRowText(pin.nickname, detail, status, isUrgent)
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (vector != null && fromName == null) {
                    BearingArrow(
                        vector,
                        if (isUrgent) colors.error else memberColor(pin, isSelf = false),
                        15.dp,
                        heading
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                }
                Text(
                    text = trailing,
                    fontFamily = BitchatFontFamily,
                    fontSize = if (vector != null) 14.sp else 12.sp,
                    lineHeight = 20.sp,
                    fontWeight = if (vector != null) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (vector != null) colors.onSurface else palette.textTertiary
                )
            }
            if (vector != null && fromName != null) {
                Text(
                    text = stringResource(R.string.crew_member_from, fromName),
                    fontFamily = BitchatFontFamily,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = palette.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 96.dp)
                )
            }
            pin.batteryPercent?.let { BatteryLevel(it) }
        }
    }
}

@Composable
private fun BatteryLevel(percent: Int) {
    val palette = LocalBitchatPalette.current
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val tint = when {
        percent > LOW_BATTERY_PERCENT -> palette.textTertiary
        // The accent alone is too faint for text this small on a light background.
        isLight -> lerp(palette.accentOrange, Color.Black, 0.4f)
        else -> palette.accentOrange
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(modifier = Modifier.size(width = 17.dp, height = 9.dp)) {
            val line = 1.dp.toPx()
            val body = Size(14.dp.toPx(), size.height)
            drawRoundRect(
                tint,
                topLeft = Offset(line / 2, line / 2),
                size = Size(body.width - line, body.height - line),
                cornerRadius = CornerRadius(2.dp.toPx()),
                style = Stroke(line)
            )
            drawRoundRect(
                tint,
                topLeft = Offset(line * 2, line * 2),
                size = Size((body.width - line * 4) * percent.coerceIn(0, 100) / 100f, body.height - line * 4),
                cornerRadius = CornerRadius(line / 2)
            )
            drawLine(
                tint,
                Offset(size.width - line, size.height / 3),
                Offset(size.width - line, size.height * 2 / 3),
                line * 1.3f
            )
        }
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = stringResource(R.string.crew_battery, percent),
            fontFamily = BitchatFontFamily,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = tint
        )
    }
}

private const val LOW_BATTERY_PERCENT = 20

// Our live location

/**
 * Our live location. While sharing works it is one slim bar, so that the radar follows right
 * after it; otherwise it is a card with the duration to pick and whatever keeps sharing from
 * working.
 */
@Composable
private fun ShareControl(state: CrewRadarState, actions: CrewRadarActions) {
    val share = state.share
    Column(
        modifier = Modifier
            .padding(top = 12.dp)
            .animateContentSize()
    ) {
        if (share != null && state.blocker == CrewLocationBlocker.NONE) {
            LiveShareBar(share, state, actions)
        } else {
            CrewCard { ShareCard(state, actions) }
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
    val colors = MaterialTheme.colorScheme
    val (status, isProblem) = shareStatus(state)
    val tint = if (isProblem) colors.error else colors.primary
    val switchDescription = stringResource(R.string.crew_share_title)
    Row(
        modifier = Modifier
            .padding(horizontal = SheetHorizontalPadding)
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(tint.copy(alpha = 0.10f))
            .defaultMinSize(minHeight = 52.dp)
            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (!isProblem) {
                LiveDot(tint)
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = status,
                fontFamily = BitchatFontFamily,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.SemiBold,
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
        Switch(
            checked = true,
            onCheckedChange = actions.onSharingChange,
            modifier = Modifier.semantics { contentDescription = switchDescription }
        )
    }
}

/** The time left on the running share; picking a duration starts it again from now. */
@Composable
private fun DurationChip(share: CrewShare, nowMs: Long, onSelect: (CrewShareDuration) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    var isOpen by remember { mutableStateOf(false) }
    val left = timeLeft(share, nowMs)
    val description = stringResource(R.string.cd_crew_share_duration, left)
    Box(contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(RoundedCornerShape(50))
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
                    .clip(RoundedCornerShape(50))
                    .background(colors.surface)
                    .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = left,
                    fontFamily = BitchatFontFamily,
                    fontSize = 12.sp,
                    color = colors.onSurface,
                    maxLines = 1
                )
                Icon(
                    Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                    tint = palette.textTertiary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            TertiaryText(
                stringResource(R.string.crew_share_for),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
            CrewShareDuration.entries.forEach { duration ->
                DropdownMenuItem(
                    text = { Text(stringResource(duration.label()), fontFamily = BitchatFontFamily) },
                    trailingIcon = if (duration == share.duration) {
                        { Icon(Icons.Filled.Check, contentDescription = null, tint = colors.primary) }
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
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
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
            .padding(start = SheetRowHorizontal, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Outlined.ShareLocation,
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.size(SheetRowLeadingSlot)
        )
        Spacer(modifier = Modifier.width(SheetRowLeadingGutter))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.crew_share_title),
                fontFamily = BitchatFontFamily,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = if (state.isSharing) colors.primary else colors.onSurface
            )
            Text(
                text = status,
                fontFamily = BitchatFontFamily,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = if (isProblem) colors.error else palette.textTertiary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(checked = state.isSharing, onCheckedChange = null)
    }
    if (state.blocker != CrewLocationBlocker.NONE) {
        SheetCardDivider()
        BlockerRow(state.blocker, actions.onResolveBlocker)
    }
    Column(
        modifier = Modifier.padding(
            start = SheetRowHorizontal,
            end = SheetRowHorizontal,
            bottom = 14.dp
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        DurationPicker(state.duration, actions.onDurationChange)
        TertiaryText(
            stringResource(
                R.string.crew_share_note,
                minutes(CrewPinSharer.PIN_TTL_SECONDS * 1000L)
            )
        )
    }
}

@Composable
private fun LiveDot(color: Color) {
    Box(
        modifier = Modifier
            .size(7.dp)
            .clip(RoundedCornerShape(50))
            .background(color)
    )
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
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(palette.inputButton)
            .padding(3.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        CrewShareDuration.entries.forEach { duration ->
            val isSelected = duration == selected
            Box(
                modifier = Modifier
                    .weight(if (duration == CrewShareDuration.UNTIL_STOPPED) 1.6f else 1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isSelected) colors.surface else Color.Transparent)
                    .selectable(
                        selected = isSelected,
                        role = Role.RadioButton,
                        onClick = { onSelect(duration) }
                    )
                    .defaultMinSize(minHeight = 40.dp)
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(duration.label()),
                    fontFamily = BitchatFontFamily,
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isSelected) colors.primary else colors.onSurfaceVariant,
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
            .padding(start = SheetRowHorizontal, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(message),
            fontFamily = BitchatFontFamily,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier
                .weight(1f)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
        TextButton(onClick = onResolve, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
            Text(stringResource(action), fontFamily = BitchatFontFamily)
        }
    }
}

// Check-ins

/** Everyday statuses in one track, and the two that alert the crew set apart beneath it. */
@Composable
private fun CheckInButtons(current: CrewCheckInStatus?, onCheckIn: (CrewCheckInStatus) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(colors.background)
                .padding(4.dp)
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf(CrewCheckInStatus.SAFE, CrewCheckInStatus.MOVING, CrewCheckInStatus.AT_MEETUP).forEach {
                val isCurrent = it == current
                CheckInButton(
                    status = it,
                    isCurrent = isCurrent,
                    background = if (isCurrent) colors.primary.copy(alpha = 0.12f) else Color.Transparent,
                    tint = if (isCurrent) colors.primary else colors.onSurfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    onClick = { onCheckIn(it) }
                )
            }
        }
        Row(
            modifier = Modifier.height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(CrewCheckInStatus.NEED_HELP, CrewCheckInStatus.SOS).forEach {
                val isCurrent = it == current
                CheckInButton(
                    status = it,
                    isCurrent = isCurrent,
                    background = if (isCurrent) colors.error else colors.error.copy(alpha = 0.10f),
                    tint = if (isCurrent) colors.onError else colors.error,
                    shape = RoundedCornerShape(14.dp),
                    onClick = { onCheckIn(it) }
                )
            }
        }
    }
}

@Composable
private fun RowScope.CheckInButton(
    status: CrewCheckInStatus,
    isCurrent: Boolean,
    background: Color,
    tint: Color,
    shape: Shape,
    onClick: () -> Unit
) {
    // Beside the icon, a label in large type would not fit a third of a phone.
    val isStacked = LocalDensity.current.fontScale > 1.15f
    val description = stringResource(statusLabel(status))
    val label = if (status == CrewCheckInStatus.AT_MEETUP) {
        stringResource(R.string.crew_status_meetup_short)
    } else {
        description
    }
    val content: @Composable () -> Unit = {
        Icon(statusIcon(status), contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        Text(
            text = label,
            fontFamily = BitchatFontFamily,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = if (isCurrent || status.isUrgent) FontWeight.SemiBold else FontWeight.Medium,
            color = tint,
            textAlign = TextAlign.Center
        )
    }
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .clip(shape)
            .background(background)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                selected = isCurrent
            }
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        if (isStacked) {
            Column(
                modifier = Modifier.clearAndSetSemantics { },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) { content() }
        } else {
            Row(
                modifier = Modifier.clearAndSetSemantics { },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) { content() }
        }
    }
}

private fun statusIcon(status: CrewCheckInStatus): ImageVector = when (status) {
    CrewCheckInStatus.SAFE -> Icons.Outlined.CheckCircle
    CrewCheckInStatus.MOVING -> Icons.AutoMirrored.Outlined.DirectionsWalk
    CrewCheckInStatus.AT_MEETUP -> Icons.Outlined.Flag
    CrewCheckInStatus.NEED_HELP -> Icons.Outlined.Support
    CrewCheckInStatus.SOS -> Icons.Outlined.Sensors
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
    val palette = LocalBitchatPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Outlined.Lock,
            contentDescription = null,
            tint = palette.textTertiary,
            modifier = Modifier.size(13.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        TertiaryText(stringResource(R.string.crew_privacy_footer))
    }
}

// Formatting

@Composable
private fun TertiaryText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        fontFamily = BitchatFontFamily,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        color = LocalBitchatPalette.current.textTertiary
    )
}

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
