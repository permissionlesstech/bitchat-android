package com.bitchat.android.ui

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.zIndex
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.sheet.rememberTopBarAlpha
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import com.bitchat.android.ui.theme.sosHoldFill
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.animation.core.Animatable
import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.ui.theme.animatePaperColorAsState
import android.app.Application
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.animateBounds
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRevealEach
import com.bitchat.android.core.ui.component.paper.PaperRevealRows
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwitch
import com.bitchat.android.core.ui.component.paper.easedTextHeight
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
import com.bitchat.android.groups.CrewRadarStore
import com.bitchat.android.groups.CrewRelativeVector
import com.bitchat.android.groups.CrewShare
import com.bitchat.android.groups.CrewShareDuration
import com.bitchat.android.groups.CrewShareHealth
import com.bitchat.android.onboarding.AccessPrompt
import com.bitchat.android.onboarding.AccessPromptsViewModel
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
import kotlinx.coroutines.launch

/** What the crew radar shows: pins of current members only, already pruned for [nowMs]. */
@Immutable
internal data class CrewRadarState(
    val groupName: String,
    val memberCount: Int,
    val myFingerprint: String,
    /** Our nickname in the group, whose letter stands on our avatar. */
    val myNickname: String = "",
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
    /** Whether the user shows their own position on the radar without sharing it. */
    val showsPosition: Boolean = false,
    /** What keeps [showsPosition] from working. */
    val positionBlocker: CrewLocationBlocker = CrewLocationBlocker.NONE,
    /**
     * Our position read on this device only, while [showsPosition]. Never sent; centers the
     * radar on us while we do not share.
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
    val onShowsPositionChange: (Boolean) -> Unit,
    val onResolveShareBlocker: () -> Unit,
    val onResolvePositionBlocker: () -> Unit,
    /** Urgent statuses are confirmed by the caller before they are sent. */
    val onCheckIn: (CrewCheckInStatus) -> Unit,
    /** SOS, already confirmed by holding its button. */
    val onSosHeld: () -> Unit,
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
    accessPrompts: AccessPromptsViewModel,
    onDismiss: () -> Unit,
    /** Set to false to close it from the outside: it slides down, then calls [onDismiss]. */
    isOpen: Boolean = true
) {
    val context = LocalContext.current
    val application = context.applicationContext as Application
    val crew = rememberCrew(group)
    LifecycleStartEffect(crew) {
        crew.onRadarShown()
        onStopOrDispose { crew.onRadarHidden() }
    }
    val storedPins by crew.pins.collectAsStateWithLifecycle()
    val share by crew.share.collectAsStateWithLifecycle()
    val shareHealth by crew.shareHealth.collectAsStateWithLifecycle()
    val lastCheckIn by crew.lastCheckIn.collectAsStateWithLifecycle()
    val ownPosition by crew.ownPosition.collectAsStateWithLifecycle()
    val showsPosition by crew.showsPosition.collectAsStateWithLifecycle()
    val nowMs = rememberClock()

    val pins = rememberCurrentPins(storedPins, group, nowMs)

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
    // Asked after a call for help has gone out, so that it never holds one back.
    var offersSharing by rememberSaveable(group.peerID) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val state = CrewRadarState(
        groupName = group.name,
        memberCount = group.members.size,
        myFingerprint = myFingerprint,
        myNickname = group.members.firstOrNull { it.fingerprint == myFingerprint }?.nickname.orEmpty(),
        pins = pins,
        nowMs = nowMs,
        share = share,
        shareHealth = shareHealth,
        duration = share?.duration ?: pickedDuration,
        lastCheckIn = lastCheckIn?.takeIf { it.isLiveAt(nowMs) },
        blocker = access.blocker.takeIf { share != null || wantsSharing } ?: CrewLocationBlocker.NONE,
        showsPosition = showsPosition,
        positionBlocker = access.blocker.takeIf { showsPosition } ?: CrewLocationBlocker.NONE,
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
        onShowsPositionChange = { shows ->
            // Location allowed for this must not start a share that was left waiting for it.
            wantsSharing = false
            crew.setShowsPosition(shows)
            if (shows && access.blocker != CrewLocationBlocker.NONE) access.request()
        },
        onResolveShareBlocker = access.request,
        onResolvePositionBlocker = {
            wantsSharing = false
            access.request()
        },
        onCheckIn = { status -> if (status.isUrgent) confirming = status else crew.checkIn(status) },
        onSosHeld = {
            crew.checkIn(CrewCheckInStatus.SOS)
            offersSharing = share == null
        },
        onFollowsPhoneChange = { followsPhone = it }
    )
    val heading = rememberDeviceHeading(
        enabled = hasCompass && followsPhone && center != null,
        // Only for the declination, computed on the device.
        referenceLatitude = center?.latitude,
        referenceLongitude = center?.longitude
    )

    BitchatBottomSheet(
        onDismissRequest = onDismiss,
        isOpen = isOpen,
        // The list runs on behind the navigation bar and pads itself.
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            BitchatSheetTopBar(
                title = { CrewSheetTitle(state.groupName, state.memberCount) },
                onClose = onDismiss,
                backgroundAlpha = rememberTopBarAlpha(listState),
                modifier = Modifier.zIndex(1f)
            )
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = PaperSpacing.Screen,
                    end = PaperSpacing.Screen,
                    top = 8.dp,
                    bottom = 28.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                )
            ) {
                crewRadarItems(state, center, actions, heading = { heading.value })
            }
            NotificationPrompt(
                viewModel = accessPrompts,
                moment = AccessPrompt.CREW_ALERTS,
                text = stringResource(R.string.prompt_notifications_crew, group.name),
                relevant = true,
                // Someone asking for help, us included, comes first.
                busy = confirming != null || offersSharing || pins.any { it.checkIn?.value?.status?.isUrgent == true },
                // The sheet runs behind the navigation bar, so the prompt keeps clear of it.
                modifier = Modifier.navigationBarsPadding()
            )
        }
    }

    confirming?.let { status ->
        UrgentCheckInDialog(
            status = status,
            groupName = group.name,
            includesPin = share != null,
            onConfirm = {
                crew.checkIn(status)
                offersSharing = share == null
            },
            onDismiss = { confirming = null }
        )
    }
    if (offersSharing) {
        ConfirmationDialog(
            title = stringResource(R.string.crew_offer_share_title),
            text = stringResource(R.string.crew_offer_share_text, group.name),
            confirm = R.string.crew_offer_share_confirm,
            onConfirm = {
                actions.onSharingChange(true)
                // Whether it worked, or what it still needs, shows at the top.
                scope.launch { listState.animateScrollToItem(0) }
            },
            onDismiss = { offersSharing = false },
            dismiss = R.string.not_now,
            confirmStyle = PaperButtonStyle.Primary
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
            icon = PaperIcons.Radar,
            tint = palette.action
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
            Row {
                Text(
                    text = groupName,
                    style = PaperType.monoValue.copy(fontSize = 11.sp),
                    color = palette.inkFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Text(
                    text = " · ",
                    style = PaperType.monoValue.copy(fontSize = 11.sp),
                    color = palette.inkFaint
                )
                Text(
                    text = pluralStringResource(R.plurals.crew_member_count, memberCount, memberCount),
                    style = PaperType.monoValue.copy(fontSize = 11.sp, textDirection = TextDirection.Content),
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
 *
 * The items ease their own heights, so that what is below them follows. `animateItem()` would lag
 * behind them, and gaps are inside the items to ease along.
 */
internal fun LazyListScope.crewRadarItems(
    state: CrewRadarState,
    center: CrewRadarCenter?,
    actions: CrewRadarActions,
    heading: () -> Float
) {
    // Directions need our own position; without it, the radar shows the crew around one another.
    val reference = (center as? CrewRadarCenter.Self)?.location
    val others = state.pins.filter { it.fingerprint != state.myFingerprint }
    // A member alone at the center draws no radar, so the roster measures nothing from them.
    val rosterCenter = center.takeIf { center !is CrewRadarCenter.Member ||
        others.any { it.location != null && it.fingerprint != center.pin.fingerprint } }

    // Always there, with or without alerts: a list at its top holds on to it and so shows an alert
    // that arrives, while one scrolled further down stays put, so that nothing moves under a finger.
    item(key = "alerts") {
        PaperRevealEach(
            items = CrewRadarStore.urgent(state.pins, state.myFingerprint),
            itemKey = { it.fingerprint },
            container = { cards -> Column(modifier = Modifier.fillMaxWidth()) { cards() } }
        ) { pin ->
            Box(modifier = Modifier.padding(bottom = CrewItemGap)) {
                AlertCard(
                    pin,
                    reference,
                    state.nowMs,
                    heading,
                    onShowPosition = { actions.onShowsPositionChange(true) }.takeUnless {
                        state.isSharing || state.showsPosition
                    },
                    blocker = if (state.isSharing) state.blocker else state.positionBlocker,
                    onResolveBlocker =
                        if (state.isSharing) actions.onResolveShareBlocker else actions.onResolvePositionBlocker
                )
            }
        }
    }
    // Right under the alerts, so that sharing is always one tap from being turned off.
    item(key = "share") {
        ShareControl(state, actions)
    }
    item(key = "radar") {
        PaperCard(modifier = Modifier.padding(top = CrewItemGap).fillMaxWidth()) {
            RadarSection(state, center, others, actions, heading)
            // Sharing shows us as well, and without anyone else there is nothing to measure to.
            PaperReveal(
                state.takeIf { !it.isSharing && (it.showsPosition || others.any { pin -> pin.location != null }) }
            ) { shown ->
                PositionControl(shown, actions)
            }
        }
    }
    item(key = "crew") {
        Column(modifier = Modifier.padding(top = PaperSpacing.Group)) {
            PaperSectionHeader(text = stringResource(R.string.crew_members))
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                OwnRow(
                    nickname = state.myNickname,
                    pin = state.pins.firstOrNull { it.fingerprint == state.myFingerprint },
                    lastCheckIn = state.lastCheckIn,
                    nowMs = state.nowMs,
                    onCheckIn = actions.onCheckIn,
                    onSosHeld = actions.onSosHeld
                )
                PaperReveal(visible = others.isNotEmpty()) { PaperDivider() }
                PaperRevealRows(
                    // With what they are measured from, so that a row on its way out keeps what it said.
                    items = rosterOrder(others, rosterCenter).map { it to rosterCenter },
                    itemKey = { (pin, _) -> pin.fingerprint },
                    dividerInset = CrewMemberDividerInset
                ) { (pin, measuredFrom) ->
                    MemberRow(pin, measuredFrom, state.nowMs, heading)
                }
            }
            NoteText(
                stringResource(
                    if (state.isSharing) R.string.crew_check_in_hint_with_pin
                    else R.string.crew_check_in_hint
                ),
                modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = PaperSpacing.Label)
            )
        }
    }
    item(key = "footer") {
        PrivacyFooter(modifier = Modifier.padding(top = CrewItemGap))
    }
}

/** Between the cards of the sheet. */
private val CrewItemGap = 12.dp

/**
 * Everyone else in [group] who asked for help and still does, the latest first. For the group's
 * chat, which shows it without the radar open.
 */
@Composable
internal fun rememberCrewAlerts(group: BitchatGroup, myFingerprint: String): List<CrewMemberPin> {
    val storedPins by rememberCrew(group).pins.collectAsStateWithLifecycle()
    val pins = rememberCurrentPins(storedPins, group, rememberClock())
    return remember(pins, myFingerprint) { CrewRadarStore.urgent(pins, myFingerprint) }
}

@Composable
private fun rememberCrew(group: BitchatGroup): CrewRadarViewModel {
    val application = LocalContext.current.applicationContext as Application
    return viewModel(key = "crew-radar-${group.peerID}") { CrewRadarViewModel(application, group.peerID) }
}

/** The pins that still count at [nowMs], of those who still are members of [group]. */
@Composable
private fun rememberCurrentPins(
    storedPins: List<CrewMemberPin>,
    group: BitchatGroup,
    nowMs: Long
): List<CrewMemberPin> {
    val members = remember(group) { group.members.mapTo(HashSet()) { it.fingerprint } }
    return remember(storedPins, nowMs, members) {
        storedPins.mapNotNull { it.pruned(nowMs) }.filter { it.fingerprint in members }
    }
}

/**
 * The way to the radar on the group's page, with what matters of it right now: someone asking for
 * help, then our own sharing, then how many others share. Reads no location.
 */
@Composable
internal fun CrewRadarRow(group: BitchatGroup, myFingerprint: String, onOpen: () -> Unit) {
    val palette = LocalPaperPalette.current
    val crew = rememberCrew(group)
    val storedPins by crew.pins.collectAsStateWithLifecycle()
    val share by crew.share.collectAsStateWithLifecycle()
    val shareHealth by crew.shareHealth.collectAsStateWithLifecycle()
    val nowMs = rememberClock()
    val pins = rememberCurrentPins(storedPins, group, nowMs)
    val alerts = remember(pins, myFingerprint) { CrewRadarStore.urgent(pins, myFingerprint) }
    val sharing = pins.count { it.location != null && it.fingerprint != myFingerprint }
    val (status, tint) = when {
        alerts.isNotEmpty() -> crewAlertText(alerts) to palette.accentRed
        share != null -> {
            val (text, isProblem) = shareStatus(share, shareHealth)
            when {
                isProblem -> text to palette.accentRed
                shareHealth == CrewShareHealth.LIVE ->
                    "$text · ${timeLeft(requireNotNull(share), nowMs)}" to palette.accentGreen
                else -> text to null
            }
        }
        sharing > 0 -> pluralStringResource(R.plurals.crew_sharing_count, sharing, sharing) to palette.accentGreen
        else -> stringResource(R.string.crew_radar_no_pins) to null
    }
    PaperRow(
        title = stringResource(R.string.crew_radar_title),
        subtitle = status,
        subtitleDot = tint,
        subtitleColor = if (alerts.isEmpty()) palette.inkMuted else palette.accentRed,
        leading = { PaperRowIcon(icon = PaperIcons.Radar) },
        trailing = { RowChevron() },
        onClick = onOpen
    )
}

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
    PaperReveal(alerts.takeIf { it.isNotEmpty() }, modifier, PaperRevealStyle.Bar) { shown ->
        CrewAlertBarContent(shown, onOpen)
    }
}

@Composable
private fun CrewAlertBarContent(alerts: List<CrewMemberPin>, onOpen: () -> Unit) {
    val palette = LocalPaperPalette.current
    val text = crewAlertText(alerts)
    Row(
        modifier = Modifier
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

/** Something under way or wrong, in [tint]: an outlined wash rather than a white card. */
@Composable
private fun Modifier.tintedCard(tint: Color): Modifier {
    val isDark = LocalPaperPalette.current.isDark
    return this
        .fillMaxWidth()
        .clip(PaperShapes.Card)
        .background(tint.copy(alpha = if (isDark) 0.14f else 0.08f))
        .border(1.dp, tint.copy(alpha = if (isDark) 0.40f else 0.28f), PaperShapes.Card)
}

@Composable
private fun NoteText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.easedTextHeight(),
        style = MaterialTheme.typography.bodySmall,
        color = LocalPaperPalette.current.inkFaint
    )
}

/** The colour of a member everywhere in the app; ours is the self accent. */
@Composable
private fun memberColor(pin: CrewMemberPin, isSelf: Boolean): Color {
    val palette = LocalPaperPalette.current
    return if (isSelf) palette.accentOrange else colorForPeer(PeerIdentity.fingerprint(pin.fingerprint), palette)
}

@Composable
private fun MemberAvatar(pin: CrewMemberPin) {
    PeerAvatar(name = pin.nickname, color = memberColor(pin, isSelf = false))
}

/** Points toward [vector], turned with the phone by [heading]. */
@Composable
private fun BearingArrow(vector: CrewRelativeVector, tint: Color, size: Dp, heading: () -> Float) {
    // Counted on past a full turn, so that it swings the shorter way to the next bearing.
    val counted = remember { floatArrayOf(vector.bearingDegrees.toFloat()) }
    counted[0] += CrewHeading.shortestTurn(counted[0], vector.bearingDegrees.toFloat())
    val bearing by animateFloatAsState(
        counted[0],
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "crewBearing"
    )
    Icon(
        Icons.Filled.Navigation,
        contentDescription = null,
        tint = tint,
        modifier = Modifier
            .size(size)
            .graphicsLayer { rotationZ = CrewHeading.onScreen(bearing.toDouble(), heading()) }
    )
}

// Alerts

@Composable
private fun AlertCard(
    pin: CrewMemberPin,
    reference: CrewLocationBeacon?,
    nowMs: Long,
    heading: () -> Float,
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
            .tintedCard(palette.accentRed)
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
                MemberAvatar(pin)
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
            PaperReveal(vector?.let { AlertWay(it, distance!!, direction!!, detail) }) { way ->
                Row(modifier = Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    BearingArrow(way.vector, palette.accentRed, 30.dp, heading)
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = way.distance,
                        fontFamily = BitchatFontFamily,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.ink
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = way.direction,
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.ink
                        )
                        if (way.detail.isNotEmpty()) {
                            MonoLabel(text = way.detail, color = palette.inkFaint)
                        }
                    }
                }
            }
        }
        // What is missing before the way can be shown.
        val missing = when {
            vector != null || location == null -> null
            blocker != CrewLocationBlocker.NONE -> AlertMissing.Access(blocker)
            onShowPosition == null -> AlertMissing.Fix
            else -> AlertMissing.Position(onShowPosition)
        }
        PaperReveal(missing) { needed ->
            PaperSwap(needed, modifier = Modifier.fillMaxWidth(), contentKey = { it::class }) { shown ->
                Box(modifier = Modifier.fillMaxWidth()) {
                    when (shown) {
                        is AlertMissing.Access -> BlockerRow(shown.blocker, onResolveBlocker)
                        AlertMissing.Fix -> Text(
                            text = stringResource(R.string.crew_share_locating),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted,
                            modifier = Modifier.padding(
                                start = PaperSpacing.Card,
                                end = PaperSpacing.Card,
                                bottom = 14.dp
                            )
                        )
                        is AlertMissing.Position -> PaperButton(
                            text = stringResource(R.string.crew_alert_show_position),
                            onClick = shown.onShow,
                            style = PaperButtonStyle.Tonal,
                            compact = true,
                            modifier = Modifier.padding(start = PaperSpacing.Card, bottom = 10.dp)
                        )
                    }
                }
            }
        }
    }
}

/** The way to someone who asked for help, in words. */
@Immutable
private data class AlertWay(val vector: CrewRelativeVector, val distance: String, val direction: String, val detail: String)

/** What keeps the way to someone who asked for help from being shown. */
@Immutable
private sealed interface AlertMissing {
    class Access(val blocker: CrewLocationBlocker) : AlertMissing
    data object Fix : AlertMissing
    class Position(val onShow: () -> Unit) : AlertMissing
}

// Radar

/** What the radar is drawn from. Kept whole, so that one on its way out still shows it. */
@Immutable
private data class RadarContent(
    val state: CrewRadarState,
    val center: CrewRadarCenter?,
    /** Whoever has a place around [center]. */
    val around: List<Pair<CrewMemberPin, CrewLocationBeacon>>
)

@Composable
private fun RadarSection(
    state: CrewRadarState,
    center: CrewRadarCenter?,
    others: List<CrewMemberPin>,
    actions: CrewRadarActions,
    heading: () -> Float
) {
    val centerPin = (center as? CrewRadarCenter.Member)?.pin
    val around = others.mapNotNull { pin ->
        pin.location?.value?.takeIf { pin.fingerprint != centerPin?.fingerprint }?.let { pin to it }
    }
    PaperSwap(
        RadarContent(state, center, around),
        modifier = Modifier.fillMaxWidth(),
        contentKey = { it.center != null && it.around.isNotEmpty() }
    ) { shown ->
        if (shown.center != null && shown.around.isNotEmpty()) {
            Radar(shown.state, shown.center, shown.around, actions, heading)
        } else {
            NoRadar(shown.center)
        }
    }
}

/** Why there is no radar yet. */
@Composable
private fun NoRadar(center: CrewRadarCenter?) {
    val palette = LocalPaperPalette.current
    val centerPin = (center as? CrewRadarCenter.Member)?.pin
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
            modifier = Modifier.weight(1f).easedTextHeight()
        )
    }
}

@Composable
private fun Radar(
    state: CrewRadarState,
    center: CrewRadarCenter,
    around: List<Pair<CrewMemberPin, CrewLocationBeacon>>,
    actions: CrewRadarActions,
    heading: () -> Float
) {
    val palette = LocalPaperPalette.current
    val vectors = around.map { (pin, location) -> pin to center.vectorTo(location) }
    val scaleMeters = radarScaleMeters(vectors.maxOf { (_, vector) -> vector.distanceMeters })
    val centerLine = when (center) {
        is CrewRadarCenter.Self ->
            if (center.isShared) null else stringResource(R.string.crew_radar_center_local)
        is CrewRadarCenter.Member -> stringResource(R.string.crew_radar_center_member, center.pin.nickname)
        is CrewRadarCenter.Middle -> stringResource(R.string.crew_radar_center_middle)
    }
    val memberDescriptions = vectors.map { (pin, vector) ->
        stringResource(
            R.string.cd_crew_radar_member,
            pin.nickname,
            formatDistance(vector.distanceMeters),
            stringResource(vector.cardinal.labels().spoken)
        )
    }
    val summary = stringResource(
        R.string.cd_crew_radar_summary,
        listOfNotNull(centerLine, memberDescriptions.joinToString("; ")).joinToString(". ")
    )
    val members = vectors.map { (pin, vector) -> radarMember(pin, vector) } +
        listOfNotNull((center as? CrewRadarCenter.Member)?.let { radarMember(it.pin, vector = null) })
    val mark = when (center) {
        is CrewRadarCenter.Self -> if (center.isShared) RadarMark.SELF else RadarMark.SELF_LOCAL
        is CrewRadarCenter.Member -> null
        is CrewRadarCenter.Middle -> RadarMark.MIDDLE
    }
    val motion = remember { CrewRadarMotion().apply { isOpening = true } }
    LaunchedEffect(motion) { motion.run() }
    LaunchedEffect(motion) {
        delay(RADAR_OPENING_MS)
        motion.isOpening = false
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp),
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
                    targets = { motion.targets(palette.accentRed) },
                    color = palette.instrument,
                    heading = heading,
                    modifier = Modifier.fillMaxSize()
                )
                RadarCanvas(
                    motion = motion,
                    members = members,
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
        PaperReveal(centerLine) { line ->
            Text(
                text = line,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = palette.inkMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(start = PaperSpacing.Card, end = PaperSpacing.Card, bottom = 8.dp)
                    .easedTextHeight()
                    .clearAndSetSemantics { }
            )
        }
    }
}

/** [pin] as drawn on the radar: at [vector] from its center, or right there without one. */
@Composable
private fun radarMember(pin: CrewMemberPin, vector: CrewRelativeVector?): RadarMember {
    val bearing = Math.toRadians(vector?.bearingDegrees ?: 0.0)
    val distance = vector?.distanceMeters ?: 0.0
    return RadarMember(
        id = pin.fingerprint,
        name = pin.nickname,
        color = memberColor(pin, isSelf = false),
        isUrgent = pin.checkIn?.value?.status?.isUrgent == true,
        east = (sin(bearing) * distance).toFloat(),
        north = (cos(bearing) * distance).toFloat(),
        isCenter = vector == null
    )
}

/** Puts us on the radar without telling anyone. */
@Composable
private fun PositionControl(state: CrewRadarState, actions: CrewRadarActions) {
    Column {
        PaperDivider()
        SwitchRow(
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
        RevealedBlocker(state.positionBlocker, actions.onResolvePositionBlocker)
    }
}

@Composable
private fun CompassChip(isOn: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    // On is solid ink, so it never reads as a disabled grey; off is a plain outlined card.
    val tint = easedColor(if (isOn) palette.onAction else palette.inkMuted)
    val bg = easedColor(if (isOn) palette.action else palette.card)
    val outline = easedColor(if (isOn) palette.action else palette.hairline)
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
                .border(1.dp, outline, PaperShapes.Pill)
                .defaultMinSize(minHeight = 32.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(PaperIcons.Compass, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            SteadyLabel(stringResource(R.string.crew_compass), isBold = isOn, color = tint)
        }
    }
}

internal val CrewRadarMarkerRadius = 13.dp

/** The outer ring, leaving room around it for the compass letters. */
internal fun DrawScope.crewRadarRadius(): Float = size.minDimension / 2 - 22.dp.toPx()

/**
 * Centered on [centerMark] or, without one, on one of [members]. The direction the phone points to
 * by [heading] is up. Geographic, so it is not mirrored in right-to-left layouts.
 */
@Composable
private fun RadarCanvas(
    motion: CrewRadarMotion,
    members: List<RadarMember>,
    scaleMeters: Double,
    centerMark: RadarMark?,
    heading: () -> Float,
    modifier: Modifier
) {
    val palette = LocalPaperPalette.current
    val radarAccent = palette.instrument
    val urgentAccent = palette.accentRed
    // Room for every text on the radar, which is drawn again each frame while something moves.
    val textMeasurer = rememberTextMeasurer(cacheSize = 32)
    val cardinals = listOf(
        stringResource(R.string.crew_direction_n) to 0,
        stringResource(R.string.crew_direction_e) to 90,
        stringResource(R.string.crew_direction_s) to 180,
        stringResource(R.string.crew_direction_w) to 270
    )
    val ringLabels = (1..RADAR_RINGS).map { formatDistance(scaleMeters * it / RADAR_RINGS) }
    val nameLabelStyle = MaterialTheme.typography.labelSmall
    Canvas(modifier = modifier) {
        motion.show(members, scaleMeters, centerMark)
        val turn = heading()
        val center = Offset(size.width / 2, size.height / 2)
        val radius = crewRadarRadius()
        fun at(bearing: Float, distance: Float): Offset {
            val angle = Math.toRadians((bearing - turn).toDouble())
            return Offset(
                center.x + (sin(angle) * distance).toFloat(),
                center.y - (cos(angle) * distance).toFloat()
            )
        }

        drawCircle(radarAccent.copy(alpha = if (palette.isDark) 0.08f else 0.05f), radius, center)
        for (ring in 1..RADAR_RINGS) {
            drawCircle(
                radarAccent.copy(alpha = if (ring == RADAR_RINGS) 0.30f else 0.16f),
                radius * ring / RADAR_RINGS,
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
        val disc = CrewRadarMarkerRadius.toPx()
        val gap = 3.dp.toPx()
        val bounds = Rect(Offset.Zero, size)

        // Everything with a place on the radar; the member at the center, if any, comes last.
        val turned = Math.toRadians(turn.toDouble())
        class Marker(val dot: RadarDot) {
            val member = dot.member
            val distance = dot.offset.getDistance()
            val point = center + Offset(
                (dot.offset.x * cos(turned) + dot.offset.y * sin(turned)).toFloat(),
                (dot.offset.y * cos(turned) - dot.offset.x * sin(turned)).toFloat()
            ) * radius
            // Labels clear an urgent member's ring, not only its disc.
            val reach = lerp(disc + 2.dp.toPx(), disc * 1.55f, dot.urgency)
        }
        val markers = motion.dots().map { Marker(it) }
        val obstacles = markers.map { RadarObstacle(it.point, it.reach) } + listOfNotNull(
            when (centerMark) {
                RadarMark.SELF, RadarMark.SELF_LOCAL -> RadarObstacle(center, 14.dp.toPx())
                RadarMark.MIDDLE -> RadarObstacle(center, 9.dp.toPx())
                null -> null
            }
        ) + cardinals.map { (_, degrees) ->
            // The compass letters turn with the radar.
            RadarObstacle(at(degrees.toFloat(), radius + 12.dp.toPx()), 8.dp.toPx())
        }

        // Urgent names first, then from the crowded middle outwards.
        val labelOrder = markers.indices.sortedWith(
            compareByDescending<Int> { markers[it].member.isUrgent }.thenBy { markers[it].distance }
        )
        val nameTexts = markers.map { marker ->
            textMeasurer.measure(
                marker.member.name.take(12),
                nameLabelStyle.copy(
                    fontWeight = if (marker.member.isUrgent) FontWeight.SemiBold else FontWeight.Medium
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
            previous = labelOrder.map { motion.labelSlot(markers[it].member.id) }
        )

        fun ringTexts(labels: List<String>) = labels.map {
            textMeasurer.measure(
                it,
                TextStyle(fontFamily = BitchatFontFamily, fontSize = 9.sp, color = palette.inkFaint)
            )
        }
        fun ringRects(texts: List<TextLayoutResult>, angle: Float) = texts.mapIndexed { index, text ->
            CrewRadarLayout.ringLabelRect(
                center,
                radius * (index + 1) / RADAR_RINGS,
                angle,
                Size(text.size.width.toFloat(), text.size.height.toFloat()),
                gap
            )
        }
        // Fixed to the screen, on the diagonal that is clearest of members.
        val currentRingTexts = ringTexts(ringLabels)
        val ringAngle = CrewRadarLayout.ringLabelAngle(
            { ringRects(currentRingTexts, it) },
            obstacles,
            placements.map { it.second },
            bounds,
            motion.ringAngle
        )
        motion.showRingLabels(RadarRingLabels(ringAngle, ringLabels))
        // Labels sit on a small patch of the card, so rings, pulses and other labels never
        // run through their letters.
        val labelPadX = 3.dp.toPx()
        val labelPadY = 1.dp.toPx()
        val labelCorner = CornerRadius(4.dp.toPx())
        fun backLabel(rect: Rect, alpha: Float) = drawRoundRect(
            color = palette.card.copy(alpha = 0.92f * alpha),
            topLeft = Offset(rect.left - labelPadX, rect.top - labelPadY),
            size = Size(rect.width + labelPadX * 2, rect.height + labelPadY * 2),
            cornerRadius = labelCorner
        )
        motion.ringLabels.forEach(motion.nowNanos) { labels, alpha ->
            val texts = ringTexts(labels.texts)
            ringRects(texts, labels.angle).forEachIndexed { index, rect ->
                backLabel(rect, alpha)
                drawText(texts[index], topLeft = rect.topLeft, alpha = alpha)
            }
        }

        motion.marks.forEach(motion.nowNanos) { mark, alpha ->
            when (mark) {
                RadarMark.SELF -> {
                    drawCircle(palette.accentOrange.copy(alpha = 0.22f * alpha), 14.dp.toPx(), center)
                    drawCircle(palette.accentOrange.copy(alpha = alpha), 6.dp.toPx(), center)
                }
                // Hollow while our position stays on this device.
                RadarMark.SELF_LOCAL -> {
                    drawCircle(palette.accentOrange.copy(alpha = 0.22f * alpha), 14.dp.toPx(), center)
                    drawCircle(palette.card.copy(alpha = alpha), 6.dp.toPx(), center)
                    drawCircle(
                        palette.accentOrange.copy(alpha = alpha), 6.dp.toPx(), center, style = Stroke(2.5.dp.toPx())
                    )
                }
                RadarMark.MIDDLE -> {
                    val arm = 7.dp.toPx()
                    val tint = radarAccent.copy(alpha = 0.7f * alpha)
                    drawLine(tint, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), 1.5.dp.toPx())
                    drawLine(tint, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), 1.5.dp.toPx())
                }
            }
        }
        // The member at the center last, on top, so that it stays readable when someone is close.
        markers.forEach { marker ->
            val urgency = marker.dot.urgency
            val alpha = marker.dot.presence
            val initial = textMeasurer.measure(
                avatarInitial(marker.member.name),
                TextStyle(
                    fontFamily = BitchatFontFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            )
            scale(lerp(RADAR_MARKER_FROM_SCALE, 1f, alpha), marker.point) {
                if (urgency > 0f) {
                    drawCircle(
                        urgentAccent.copy(alpha = 0.18f * urgency * alpha), disc * (1f + 1.1f * urgency), marker.point
                    )
                    drawCircle(
                        urgentAccent.copy(alpha = 0.35f * urgency * alpha), disc * (1f + 0.55f * urgency), marker.point
                    )
                }
                drawCircle(palette.card.copy(alpha = alpha), disc + 2.dp.toPx(), marker.point)
                drawCircle(lerp(marker.member.color, urgentAccent, urgency).copy(alpha = alpha), disc, marker.point)
                drawText(
                    initial,
                    color = lerp(if (palette.isDark) palette.onInk else Color.White, palette.onAccentRed, urgency),
                    topLeft = Offset(
                        marker.point.x - initial.size.width / 2,
                        marker.point.y - initial.size.height / 2
                    ),
                    alpha = alpha
                )
            }
        }
        // Names on top of every marker.
        labelOrder.forEachIndexed { order, index ->
            val marker = markers[index]
            val (slot, place) = placements[order]
            val topLeft = marker.point + motion.labelAt(marker.member.id, slot, place.topLeft - marker.point)
            backLabel(Rect(topLeft, place.size), marker.dot.presence)
            drawText(
                nameTexts[index],
                color = lerp(palette.ink, urgentAccent, marker.dot.urgency),
                topLeft = topLeft,
                alpha = marker.dot.presence
            )
        }
        motion.keepGoing()
    }
}

/** How large a member's marker is when it starts to come in. */
private const val RADAR_MARKER_FROM_SCALE = 0.6f

/**
 * The outer of the three rings, a little beyond the farthest member. The rings are evenly spaced,
 * so it is three times a round distance: then each of them has a round one.
 */
internal fun radarScaleMeters(farthestMeters: Double): Double =
    RADAR_RINGS * (RADAR_RING_STEPS_METERS.firstOrNull { it * RADAR_RINGS >= farthestMeters * 1.1 }
        ?: RADAR_RING_STEPS_METERS.last())

private const val RADAR_RINGS = 3

/** What reaches the radar while its sheet comes up is simply there. */
private const val RADAR_OPENING_MS = 300L

private val RADAR_RING_STEPS_METERS = listOf(
    20.0, 50.0, 100.0, 200.0, 500.0, 1_000.0, 2_000.0, 5_000.0, 10_000.0, 20_000.0, 50_000.0,
    100_000.0, 200_000.0, 500_000.0, 1_000_000.0, 2_000_000.0, 5_000_000.0,
    // Reaches the other side of the earth.
    7_000_000.0
)

// Members

/** Where the names in the crew list start: past the padding, the avatar and its gutter. */
private val CrewMemberDividerInset = PaperSpacing.Card + 44.dp + 12.dp

@Composable
private fun CrewRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/** The line beneath a member's name. The passing of time does not make it another [kind]. */
@Immutable
private data class CrewRowStatus(val icon: ImageVector?, val detail: String?, val age: String?) {
    val kind: Any get() = Triple(icon, detail, age != null)
}

/** A name with what we know about the member beneath it: a status, how long ago, or both. */
@Composable
private fun RowScope.CrewRowText(
    name: String,
    detail: String?,
    age: String?,
    icon: ImageVector?,
    isUrgent: Boolean
) {
    val palette = LocalPaperPalette.current
    val detailColor = if (isUrgent) palette.accentRed else palette.inkMuted
    val detailText: @Composable (String) -> Unit = { text ->
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = if (isUrgent) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = detailColor
        )
    }
    Spacer(modifier = Modifier.width(12.dp))
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = name,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = palette.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        val status = CrewRowStatus(icon, detail, age)
        PaperSwap(status, contentKey = { it.kind }) { shown ->
            Box(
                modifier = Modifier
                    .easedTextHeight()
                    // Only the current one is read out while they change over.
                    .then(if (shown.kind == status.kind) Modifier else Modifier.clearAndSetSemantics { })
            ) {
                InlineOrStacked(
                    first = shown.detail?.let {
                        {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (shown.icon != null) {
                                    Icon(
                                        shown.icon,
                                        contentDescription = null,
                                        tint = detailColor,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                }
                                detailText(it)
                            }
                        }
                    },
                    separator = { Box(modifier = Modifier.padding(horizontal = 4.dp)) { detailText("·") } },
                    second = shown.age?.let { { detailText(it) } }
                )
            }
        }
    }
    Spacer(modifier = Modifier.width(8.dp))
}

/**
 * [first] and [second] on one line with [separator] between them or, where they do not fit,
 * beneath one another without it. Either breaks between the two, never inside one.
 */
@Composable
private fun InlineOrStacked(
    first: (@Composable () -> Unit)?,
    separator: @Composable () -> Unit,
    second: (@Composable () -> Unit)?
) {
    if (first == null || second == null) {
        (first ?: second)?.invoke()
        return
    }
    Layout(contents = listOf(first, separator, second)) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val (start, between, end) = measurables.map { it.single().measure(loose) }
        val inline = listOf(start, between, end)
        if (inline.sumOf { it.width } <= constraints.maxWidth) {
            val height = inline.maxOf { it.height }
            layout(inline.sumOf { it.width }, height) {
                var x = 0
                inline.forEach {
                    it.placeRelative(x, (height - it.height) / 2)
                    x += it.width
                }
            }
        } else {
            layout(maxOf(start.width, end.width), start.height + end.height) {
                start.placeRelative(0, 0)
                end.placeRelative(0, start.height)
            }
        }
    }
}

/** Our own status and, right beneath it, the buttons that change it. */
@Composable
private fun OwnRow(
    nickname: String,
    pin: CrewMemberPin?,
    lastCheckIn: CrewCheckInOutcome?,
    nowMs: Long,
    onCheckIn: (CrewCheckInStatus) -> Unit,
    onSosHeld: () -> Unit
) {
    val hasFailed = lastCheckIn?.isSent == false
    val checkIn = pin?.checkIn
    val status = checkIn?.value?.status
    val detail = when {
        hasFailed -> stringResource(R.string.crew_check_in_failed)
        status != null -> stringResource(shortStatusLabel(status))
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
            name = nickname.ifBlank { name },
            color = LocalPaperPalette.current.accentOrange,
            modifier = Modifier.clearAndSetSemantics { }
        )
        CrewRowText(
            name = name,
            detail = detail,
            age = checkIn?.takeIf { !hasFailed }?.let { relativeTime(it.sentAtMs, nowMs) },
            icon = status?.takeIf { !hasFailed }?.let(::statusIcon),
            isUrgent = hasFailed || status?.isUrgent == true
        )
        PaperReveal(
            pin?.location?.value?.accuracyMeters?.takeIf { it in 1 until 0xFFFF },
            style = PaperRevealStyle.Inline
        ) {
            Text(
                text = stringResource(R.string.crew_accuracy, formatDistance(it.toDouble())),
                style = PaperType.monoValue.copy(textDirection = TextDirection.Content),
                color = LocalPaperPalette.current.inkFaint
            )
        }
    }
    CheckInButtons(status, onCheckIn, onSosHeld)
}

@Composable
private fun MemberRow(
    pin: CrewMemberPin,
    center: CrewRadarCenter?,
    nowMs: Long,
    heading: () -> Float
) {
    val palette = LocalPaperPalette.current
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
    val detail = status?.let { stringResource(shortStatusLabel(it)) }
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
        status?.let { stringResource(statusLabel(it)) },
        age,
        pin.batteryPercent?.let { stringResource(R.string.cd_crew_battery, it) }
    ).joinToString(", ")

    CrewRow(
        modifier = Modifier
            .background(
                if (isUrgent) palette.accentRed.copy(alpha = if (palette.isDark) 0.10f else 0.06f)
                else Color.Transparent
            )
            .clearAndSetSemantics { contentDescription = description }
    ) {
        MemberAvatar(pin)
        CrewRowText(pin.nickname, detail, age, status?.let(::statusIcon), isUrgent)
        Column(horizontalAlignment = Alignment.End) {
            PaperSwap(
                CrewRowPlace(trailing, vector, hasArrow = vector != null && fromName == null),
                alignment = Alignment.CenterEnd,
                contentKey = { it.kind }
            ) { shown ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (shown.vector != null && shown.hasArrow) {
                        BearingArrow(
                            shown.vector,
                            if (isUrgent) palette.accentRed else memberColor(pin, isSelf = false),
                            15.dp,
                            heading
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = shown.text,
                        style = if (shown.vector != null) {
                            PaperType.monoValue.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        } else {
                            PaperType.monoValue
                        },
                        color = if (shown.vector != null) palette.ink else palette.inkFaint
                    )
                }
            }
            PaperReveal(pin.batteryPercent) { BatteryLevel(it, modifier = Modifier.padding(top = 2.dp)) }
        }
    }
}

/** Where a member is, at the end of their row. Another distance does not make it another [kind]. */
@Immutable
private data class CrewRowPlace(val text: String, val vector: CrewRelativeVector?, val hasArrow: Boolean) {
    val kind: Any get() = if (vector != null) hasArrow else text
}

@Composable
private fun BatteryLevel(percent: Int, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    val tint = if (percent > LOW_BATTERY_PERCENT) palette.inkFaint else palette.accentOrange
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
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
            style = PaperType.monoValue.copy(fontSize = 11.sp, lineHeight = 15.sp),
            color = tint
        )
    }
}

private const val LOW_BATTERY_PERCENT = 20

// Our live location

/**
 * Our live location. While sharing works it is one row, so that the radar follows right after
 * it; otherwise it is a card with the duration to pick and whatever keeps sharing from working.
 */
@Composable
private fun ShareControl(state: CrewRadarState, actions: CrewRadarActions) {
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
private fun shareStatus(share: CrewShare?, health: CrewShareHealth): Pair<String, Boolean> = when {
    share == null -> stringResource(
        R.string.crew_share_off_hint,
        seconds(CrewPinSharer.UPDATE_INTERVAL_MS)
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
private fun SwitchRow(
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
    val (status, isProblem) = shareStatus(state.share, state.shareHealth)
    val tint = if (isProblem) palette.accentRed else palette.accentGreen
    val switchDescription = stringResource(R.string.crew_share_title)
    val left = timeLeft(share, state.nowMs)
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
            .tintedCard(tint)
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
                DurationPicker(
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
    val (status, isProblem) = shareStatus(state.share, state.shareHealth)
    SwitchRow(
        title = stringResource(R.string.crew_share_title),
        subtitle = status,
        isOn = state.isSharing,
        onChange = actions.onSharingChange,
        isProblem = isProblem
    )
    RevealedBlocker(state.blocker, actions.onResolveShareBlocker)
    Column(
        modifier = Modifier.padding(start = PaperSpacing.Card, end = PaperSpacing.Card, top = 2.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        DurationPicker(state.duration, actions.onDurationChange)
        NoteText(
            stringResource(
                R.string.crew_share_note,
                minutes(CrewPinSharer.PIN_TTL_SECONDS * 1000L)
            )
        )
    }
}

@Composable
private fun timeLeft(share: CrewShare, nowMs: Long): String {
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

/**
 * The durations in one track. Each segment is as wide as its label needs plus an equal share of
 * what is left, because "Until I stop" needs far more than "1 h". Where they do not fit side by
 * side, as in very large type, the last one takes a line of its own.
 */
@Composable
private fun DurationPicker(
    selected: CrewShareDuration,
    onSelect: (CrewShareDuration) -> Unit,
    trackColor: Color = LocalPaperPalette.current.segmentedTrack
) {
    SegmentTrack(
        selectedIndex = CrewShareDuration.entries.indexOf(selected),
        rowWidths = { natural, width, gap ->
            val spare = width - gap * (natural.size - 1) - natural.sum()
            if (spare >= 0) {
                listOf(natural.map { it + spare / natural.size })
            } else {
                val short = natural.size - 1
                listOf(List(short) { (width - gap * (short - 1)) / short }, listOf(width))
            }
        },
        modifier = Modifier.selectableGroup(),
        trackColor = trackColor
    ) {
        CrewShareDuration.entries.forEach { duration ->
            DurationSegment(duration, isSelected = duration == selected, onClick = { onSelect(duration) })
        }
    }
}

@Composable
private fun DurationSegment(duration: CrewShareDuration, isSelected: Boolean, onClick: () -> Unit) {
    val spoken = duration.spokenLabel()
    Box(
        modifier = Modifier
            .clip(SegmentShape)
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = spoken }
            .defaultMinSize(minWidth = 44.dp, minHeight = 48.dp)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        SteadyLabel(
            text = stringResource(duration.label()),
            isBold = isSelected,
            color = segmentTint(isSelected),
            modifier = Modifier.clearAndSetSemantics { }
        )
    }
}

@StringRes
private fun CrewShareDuration.label(): Int = when (this) {
    CrewShareDuration.ONE_HOUR -> R.string.crew_share_duration_1_h
    CrewShareDuration.THREE_HOURS -> R.string.crew_share_duration_3_h
    CrewShareDuration.EIGHT_HOURS -> R.string.crew_share_duration_8_h
    CrewShareDuration.UNTIL_STOPPED -> R.string.crew_share_duration_until_stopped
}

/** "3 hours" where the label only has room for "3 h". */
@Composable
private fun CrewShareDuration.spokenLabel(): String {
    val hours = durationMs?.let { (it / DateUtils.HOUR_IN_MILLIS).toInt() }
        ?: return stringResource(label())
    return pluralStringResource(R.plurals.cd_crew_share_duration_hours, hours, hours)
}

/** A [BlockerRow] under a rule while there is something to resolve. */
@Composable
private fun RevealedBlocker(blocker: CrewLocationBlocker, onResolve: () -> Unit) {
    PaperReveal(blocker.takeIf { it != CrewLocationBlocker.NONE }) { shown ->
        Column {
            PaperDivider()
            BlockerRow(shown, onResolve)
        }
    }
}

@Composable
private fun BlockerRow(blocker: CrewLocationBlocker, onResolve: () -> Unit) {
    val palette = LocalPaperPalette.current
    val (message, action) = when (blocker) {
        CrewLocationBlocker.NEEDS_PERMISSION -> R.string.crew_location_needed to R.string.crew_allow
        CrewLocationBlocker.PERMISSION_BLOCKED ->
            R.string.crew_location_permission_blocked to R.string.crew_open_settings
        CrewLocationBlocker.NEEDS_PRECISE -> R.string.crew_location_needs_precise to R.string.crew_allow
        CrewLocationBlocker.PRECISE_BLOCKED ->
            R.string.crew_location_needs_precise to R.string.crew_open_settings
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
                .easedTextHeight()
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

/**
 * The track that segments to choose from sit in, drawn as `PaperSegmented`: a lifted card slides to
 * the one at [selectedIndex], and fades where there is none. Not a pill, because its segments can
 * take two lines.
 *
 * [rowWidths] says how wide the segments of each row are, given the width each one would like, the
 * width of the track and the gap between them.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SegmentTrack(
    selectedIndex: Int,
    rowWidths: (natural: List<Int>, width: Int, gap: Int) -> List<List<Int>>,
    modifier: Modifier = Modifier,
    trackColor: Color = LocalPaperPalette.current.segmentedTrack,
    segments: @Composable () -> Unit
) {
    val palette = LocalPaperPalette.current
    val held = remember { intArrayOf(0) }
    if (selectedIndex >= 0) held[0] = selectedIndex
    val thumbIndex = held[0]
    LookaheadScope {
        val thumb = @Composable {
            // Without a choice it leaves, so that it comes in at the next one instead of sliding there.
            PaperReveal(visible = selectedIndex >= 0, style = PaperRevealStyle.Overlay) {
                Box(
                    modifier = Modifier
                        .animateBounds(this@LookaheadScope, boundsTransform = { _, _ ->
                            tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)
                        })
                        .fillMaxSize()
                        .paperSurface(palette, SegmentShape, palette.segmentedThumb, PaperElevation.Raised)
                )
            }
        }
        Layout(
            modifier = modifier
                .fillMaxWidth()
                .background(trackColor, SegmentTrackShape)
                .then(
                    if (palette.useCardHairline) {
                        Modifier.border(1.dp, palette.hairline, SegmentTrackShape)
                    } else {
                        Modifier
                    }
                )
                .padding(4.dp),
            contents = listOf(thumb, segments)
        ) { (thumbs, measurables), constraints ->
            val gap = 4.dp.roundToPx()
            val width = constraints.maxWidth
            val remaining = measurables.iterator()
            val rows = rowWidths(measurables.map { it.maxIntrinsicWidth(Constraints.Infinity) }, width, gap).map { row ->
                val sized = row.map { remaining.next() to it }
                val height = sized.maxOf { (segment, segmentWidth) -> segment.minIntrinsicHeight(segmentWidth) }
                sized.map { (segment, segmentWidth) -> segment.measure(Constraints.fixed(segmentWidth, height)) }
            }
            val places = buildList {
                var y = 0
                rows.forEach { row ->
                    var x = 0
                    row.forEach {
                        add(IntOffset(x, y))
                        x += it.width + gap
                    }
                    y += row.first().height + gap
                }
            }
            val placeables = rows.flatten()
            val lifted = thumbs.map {
                it.measure(Constraints.fixed(placeables[thumbIndex].width, placeables[thumbIndex].height))
            }
            layout(width, rows.sumOf { it.first().height } + gap * (rows.size - 1)) {
                lifted.forEach { it.placeRelative(places[thumbIndex]) }
                placeables.forEachIndexed { index, segment -> segment.placeRelative(places[index]) }
            }
        }
    }
}

private val SegmentShape = RoundedCornerShape(24.dp)
private val SegmentTrackShape = RoundedCornerShape(28.dp)

@Composable
private fun segmentTint(isSelected: Boolean): Color {
    val palette = LocalPaperPalette.current
    return easedColor(if (isSelected) palette.onSegmentedThumb else palette.inkMuted)
}

@Composable
private fun easedColor(target: Color): Color = animatePaperColorAsState(
    targetValue = target,
    animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
    label = "crewColor"
).value

/** A label that takes the room of its bold self either way, so that nothing beside it moves. */
@Composable
private fun SteadyLabel(text: String, isBold: Boolean, color: Color, modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        val style = MaterialTheme.typography.labelMedium.copy(textAlign = TextAlign.Center)
        Text(
            text = text,
            style = style.copy(fontWeight = FontWeight.SemiBold),
            color = Color.Transparent,
            modifier = Modifier.clearAndSetSemantics { }
        )
        Text(
            text = text,
            style = style.copy(fontWeight = if (isBold) FontWeight.SemiBold else FontWeight.Medium),
            color = color
        )
    }
}

/** The statuses in one track, and beneath it SOS, which takes a hold. */
@Composable
private fun CheckInButtons(
    current: CrewCheckInStatus?,
    onCheckIn: (CrewCheckInStatus) -> Unit,
    onSosHeld: () -> Unit
) {
    Column(
        modifier = Modifier.padding(start = PaperSpacing.Card, end = PaperSpacing.Card, bottom = PaperSpacing.Card),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Two by two in large type, where four side by side would break words apart.
        val perRow = if (LocalDensity.current.fontScale > 1.3f) 2 else 4
        val statuses = CrewCheckInStatus.entries.filter { it != CrewCheckInStatus.SOS }
        SegmentTrack(
            selectedIndex = statuses.indexOf(current),
            rowWidths = { natural, width, gap ->
                natural.map { (width - gap * (perRow - 1)) / perRow }.chunked(perRow)
            }
        ) {
            statuses.forEach {
                CheckInButton(status = it, isCurrent = it == current, onClick = { onCheckIn(it) })
            }
        }
        SosButton(
            onHeld = onSosHeld,
            // Holding is out of reach with a screen reader, so there SOS asks first.
            onAccessibilityClick = { onCheckIn(CrewCheckInStatus.SOS) }
        )
    }
}

@Composable
private fun CheckInButton(
    status: CrewCheckInStatus,
    isCurrent: Boolean,
    onClick: () -> Unit
) {
    val description = stringResource(statusLabel(status))
    val tint = segmentTint(isCurrent)
    Column(
        modifier = Modifier
            .clip(SegmentShape)
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                selected = isCurrent
                onClick { onClick(); true }
            }
            .defaultMinSize(minHeight = 56.dp)
            .padding(horizontal = 2.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
    ) {
        Icon(statusIcon(status), contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Text(
            text = stringResource(shortStatusLabel(status)),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
            color = tint,
            textAlign = TextAlign.Center
        )
    }
}

internal const val SOS_HOLD_MS = 1_500

/** Sends SOS once held long enough. It fills up meanwhile, and empties when let go too early. */
@Composable
internal fun SosButton(onHeld: () -> Unit, onAccessibilityClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val fill = remember { Animatable(0f) }
    val currentOnHeld by rememberUpdatedState(onHeld)
    val label = stringResource(R.string.crew_sos_hold)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clip(PaperShapes.Pill)
            .background(palette.accentRed)
            .drawBehind {
                val width = size.width * fill.value
                val left = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
                drawRect(
                    color = palette.sosHoldFill,
                    topLeft = Offset(left, 0f),
                    size = Size(width, size.height)
                )
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val hold = scope.launch {
                            // Timed by the frame clock. An animation would follow the system's
                            // animation speed, and with animations off a touch would send SOS.
                            val start = withFrameMillis { it }
                            var held = 0L
                            while (held < SOS_HOLD_MS) {
                                fill.snapTo(held / SOS_HOLD_MS.toFloat())
                                held = withFrameMillis { it - start }
                            }
                            fill.snapTo(1f)
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            currentOnHeld()
                        }
                        try {
                            tryAwaitRelease()
                        } finally {
                            hold.cancel()
                            scope.launch { fill.animateTo(0f, tween(BitchatMotion.STANDARD_MS)) }
                        }
                    }
                )
            }
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                onClick { onAccessibilityClick(); true }
            }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
    ) {
        Icon(
            statusIcon(CrewCheckInStatus.SOS),
            contentDescription = null,
            tint = palette.onAccentRed,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = palette.onAccentRed
        )
    }
}

/** The glyph for a status in our own interface; the message a check-in posts keeps its emoji. */
private fun statusIcon(status: CrewCheckInStatus): ImageVector = when (status) {
    CrewCheckInStatus.SAFE -> PaperIcons.CircleCheck
    CrewCheckInStatus.MOVING -> PaperIcons.Footprints
    CrewCheckInStatus.AT_MEETUP -> PaperIcons.Flag
    CrewCheckInStatus.NEED_HELP -> PaperIcons.LifeBuoy
    CrewCheckInStatus.SOS -> PaperIcons.Siren
}

/** For places that a small phone leaves little room for. */
@StringRes
private fun shortStatusLabel(status: CrewCheckInStatus): Int =
    if (status == CrewCheckInStatus.AT_MEETUP) R.string.crew_status_meetup_short else statusLabel(status)

@StringRes
internal fun statusLabel(status: CrewCheckInStatus): Int = when (status) {
    CrewCheckInStatus.SAFE -> R.string.crew_status_safe
    CrewCheckInStatus.MOVING -> R.string.crew_status_moving
    CrewCheckInStatus.AT_MEETUP -> R.string.crew_status_at_meetup
    CrewCheckInStatus.NEED_HELP -> R.string.crew_status_need_help
    CrewCheckInStatus.SOS -> R.string.crew_status_sos
}

@Composable
private fun PrivacyFooter(modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            PaperIcons.Lock,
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
        RtlBidiHelper.isolate(stringResource(R.string.crew_distance_meters, meters.roundToInt()))
    } else {
        val kilometers = NumberFormat.getNumberInstance().apply {
            maximumFractionDigits = if (meters < 10_000) 1 else 0
        }.format(meters / 1000)
        RtlBidiHelper.isolate(stringResource(R.string.crew_distance_kilometers, kilometers))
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
