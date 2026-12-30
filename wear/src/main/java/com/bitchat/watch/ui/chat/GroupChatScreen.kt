package com.bitchat.watch.ui.chat

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.crew.CrewMemberPin
import com.bitchat.android.groups.crew.CrewRadarStore
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.watch.groups.WearGroupRuntime
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.ui.TapSafeLiveTarget
import com.bitchat.watch.ui.WearGlyphs
import com.bitchat.watch.ui.WearReveal
import com.bitchat.watch.ui.crew.alertLabel
import com.bitchat.watch.ui.crew.rememberCrewClock
import com.bitchat.watch.ui.crew.rememberCrewPins
import com.bitchat.watch.ui.easedCountWidth
import com.bitchat.watch.ui.media.FullScreenImageViewer
import com.bitchat.watch.ui.theme.ChatVisualTokens
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/** The group with [conversationID] as it is now. Null once we are not in it, or while groups load. */
@Composable
internal fun rememberGroup(conversationID: String): BitchatGroup? {
    val context = LocalContext.current
    val groups by remember(context) { WearGroupRuntime.getInstance(context).groups }.collectAsState()
    return groups.firstOrNull { it.peerID == conversationID }
}

/** Calls [onGone] once we are not in the group on screen, also if that happened before it was shown. */
@Composable
internal fun OnGroupGone(conversationID: String, onGone: () -> Unit) {
    val context = LocalContext.current
    val runtime = remember(context) { WearGroupRuntime.getInstance(context) }
    val currentOnGone by rememberUpdatedState(onGone)
    LaunchedEffect(conversationID) {
        awaitGroupGone(conversationID, runtime.areGroupsLoaded, runtime.groups)
        currentOnGone()
    }
}

/** Waits for the groups to load first: until then every group is missing. */
internal suspend fun awaitGroupGone(
    conversationID: String,
    areLoaded: Flow<Boolean>,
    groups: Flow<List<BitchatGroup>>
) {
    areLoaded.first { it }
    groups.first { current -> current.none { it.peerID == conversationID } }
}

/** The chat of a private group: text, live voice and whoever asks for help. */
@Composable
internal fun GroupChatScreen(
    conversationID: String,
    active: Boolean,
    onOpenInfo: () -> Unit,
    onOpenRadar: () -> Unit,
    onOpenTextInput: () -> Unit,
    onGone: () -> Unit,
    onHorizontalGestureActive: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val runtime = remember(context) { WearGroupRuntime.getInstance(context) }
    val group = rememberGroup(conversationID)
    if (active) OnGroupGone(conversationID, onGone)
    val mesh = WearMeshService.peek()
    val privateMessages by AppStateStore.privateMessages.collectAsState()
    val messages = remember(conversationID, privateMessages) {
        AppStateStore.privateThread(conversationID, privateMessages)
    }
    var viewerPath by remember { mutableStateOf<String?>(null) }
    val liveVoice = remember(context) { LiveVoiceManager.getInstance(context) }
    // Whether anyone hears what is being recorded: there is no other way to them for voice.
    var isHeard by remember { mutableStateOf(false) }
    val voice = rememberVoiceNoteController(
        recorderFactory = {
            val target = runtime.liveVoiceTarget(conversationID)
                ?.takeIf { LiveVoicePreferences.isEnabled(context) }
            isHeard = target != null
            VoiceRecorder(context, target?.let { TapSafeLiveTarget(it) })
        }
    ) { path -> mesh?.let { sendGroupVoice(it, runtime, conversationID, path, isHeard) } }

    // A copy revealed behind a swipe stays passive, so that a cancelled swipe changes nothing.
    if (active) {
        DisposableEffect(conversationID) {
            liveVoice.showGroup(conversationID)
            WearChatState.openDm(conversationID)
            runtime.prepareLiveVoice(conversationID)
            onDispose {
                WearChatState.closeDm()
                liveVoice.clearVisibleConversation()
            }
        }
        // Also marks the group seen and takes its notifications away.
        LifecycleResumeEffect(conversationID) {
            val owner = Any()
            AppStateStore.showPrivateChat(conversationID, owner)
            onPauseOrDispose { AppStateStore.hidePrivateChat(owner) }
        }
    }

    val horizontalGestureActive = voice.isOpen || viewerPath != null
    LaunchedEffect(horizontalGestureActive) { onHorizontalGestureActive(horizontalGestureActive) }

    val alerts = group?.let { rememberCrewAlerts(runtime, it) }.orEmpty()
    ChatScaffold(
        timeline = messages,
        myPeerID = mesh?.myPeerID ?: "",
        emptyText = "Encrypted\nSay hi to the group",
        voice = voice,
        onOpenImage = { viewerPath = it },
        header = { expanded ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                GroupHeader(group?.name.orEmpty(), group?.members?.size ?: 0, expanded, onOpenInfo)
                CrewAlertPill(alerts, onOpenRadar)
            }
        },
        actionBar = { ChatActionBar(onKeyboard = onOpenTextInput, voice = voice) }
    )

    viewerPath?.let { path ->
        FullScreenImageViewer(path = path, onClose = { viewerPath = null })
    }
}

/** Everyone else in [group] who asked for help and still does, the latest first. */
@Composable
internal fun rememberCrewAlerts(runtime: WearGroupRuntime, group: BitchatGroup): List<CrewMemberPin> {
    val myFingerprint = remember { WearMeshService.peek()?.getIdentityFingerprint().orEmpty() }
    return CrewRadarStore.urgent(rememberCrewPins(runtime, group, rememberCrewClock()), myFingerprint)
}

@Composable
internal fun GroupHeader(name: String, memberCount: Int, expanded: Boolean, onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    val iconSize by animateDpAsState(
        if (expanded) 14.dp else 12.dp, tween(BitchatMotion.STANDARD_MS), label = "groupHdrIcon"
    )
    val titleSize by animateFloatAsState(
        if (expanded) 14f else 12f, tween(BitchatMotion.STANDARD_MS), label = "groupHdrTitle"
    )
    WearChatHeader(fontSize = titleSize, onClickLabel = "Open group", onClick = onClick) {
        Text(
            text = name,
            style = MaterialTheme.typography.titleSmall,
            fontSize = titleSize.sp,
            lineHeight = (titleSize * 1.3f).sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        Icon(
            imageVector = WearGlyphs.Users,
            contentDescription = "Members",
            tint = palette.inkMuted,
            modifier = Modifier.padding(start = 6.dp).size(iconSize)
        )
        Text(
            text = "$memberCount",
            style = ChatVisualTokens.MonoValueStyle,
            lineHeight = (titleSize * 1.3f).sp,
            color = palette.inkMuted,
            maxLines = 1,
            modifier = Modifier.padding(start = 2.dp).easedCountWidth()
        )
    }
}

/**
 * A red pill under the header while someone asks for help. Opens the radar.
 *
 * What can be touched reaches further down than the pill, and never into the header, whose tap leads
 * somewhere else.
 */
@Composable
internal fun CrewAlertPill(alerts: List<CrewMemberPin>, onOpen: () -> Unit) {
    val palette = LocalPaperPalette.current
    WearReveal(alerts.takeIf { it.isNotEmpty() }, style = PaperRevealStyle.Overlay) { shown ->
        Box(
            modifier = Modifier
                .widthIn(max = LocalConfiguration.current.screenWidthDp.dp * 0.78f)
                .heightIn(min = 48.dp)
                .clickable(
                    interactionSource = null,
                    indication = null,
                    onClickLabel = "Open crew radar",
                    role = Role.Button,
                    onClick = onOpen
                )
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive },
            contentAlignment = Alignment.TopCenter
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(palette.accentRed)
                    .heightIn(min = 32.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(PaperIcons.Siren, null, Modifier.size(15.dp), tint = palette.onAccentRed)
                Text(
                    text = alertLabel(shown),
                    style = ChatVisualTokens.SystemActionStyle.copy(fontWeight = FontWeight.Bold),
                    color = palette.onAccentRed,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }
    }
}
