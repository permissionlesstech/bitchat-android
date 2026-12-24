package com.bitchat.android.ui.chat

import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.BitchatScreenContainer
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.lastShown
import com.bitchat.android.features.walkie.WalkieTarget
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.ui.crew.CrewRadarSheet
import com.bitchat.android.ui.crew.rememberCrewAlerts
import com.bitchat.android.ui.message.OpenTimeline
import com.bitchat.android.ui.message.rememberMentionPeerIdentities
import com.bitchat.android.ui.people.ConversationPersonAvatar
import com.bitchat.android.ui.people.GroupAvatar
import com.bitchat.android.ui.people.groupAvatarMembers
import com.bitchat.android.ui.people.rememberConversationPerson
import com.bitchat.android.ui.theme.LocalPaperPalette

/** A chat with one person or a private group. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivateChatSheet(
    isPresented: Boolean,
    peerID: String,
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    onDismiss: () -> Unit,
    /** Called once this page has gone, whichever way. */
    onLeft: () -> Unit,
    /** Opens the overview of the group or the person. */
    onOpenInfo: () -> Unit,
    /** Opens the profile of a group member. */
    onOpenMember: (GroupMember) -> Unit = {},
    onShowSecurityVerification: (String) -> Unit = { viewModel.showSecurityVerificationSheet() },
    onOpenWalkieTalkie: (WalkieTarget) -> Unit = {}
) {
    val palette = LocalPaperPalette.current
    val privateChats by viewModel.privateChats.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val group = remember(peerID, groups) { groups.firstOrNull { it.peerID == peerID } }
    val isGroupConversation = GroupIds.isGroup(peerID)
    val myFingerprint = remember { viewModel.getMyFingerprint().lowercase() }
    var showCrewRadar by rememberSaveable(peerID) { mutableStateOf(false) }
    val pendingCrewRadarPeer by viewModel.pendingCrewRadarPeer.collectAsStateWithLifecycle()
    LaunchedEffect(peerID, pendingCrewRadarPeer) {
        if (viewModel.consumePendingCrewRadar(peerID)) {
            showCrewRadar = true
        }
    }
    // Slides away with the group it was opened for, should that go.
    val radarGroup = key(peerID, showCrewRadar) { lastShown(group.takeIf { isPresented && showCrewRadar }) }
    if (radarGroup != null) {
        CrewRadarSheet(
            group = radarGroup,
            myFingerprint = myFingerprint,
            accessPrompts = accessPrompts,
            onDismiss = { showCrewRadar = false },
            isOpen = isPresented && group != null
        )
    }

    // Someone in the group asking for help shows here too, not only on the radar.
    val crewAlerts = if (isPresented && group != null) {
        rememberCrewAlerts(group, myFingerprint)
    } else {
        emptyList()
    }

    // Start private chat when screen opens and release ownership cleanly when popped.
    LaunchedEffect(peerID) {
        viewModel.startPrivateChat(peerID)
    }
    val currentOnLeft by rememberUpdatedState(onLeft)
    DisposableEffect(peerID) {
        onDispose { currentOnLeft() }
    }

    val person = rememberConversationPerson(peerID, viewModel)
    val titleText = when {
        group != null -> group.name
        isGroupConversation -> stringResource(R.string.private_group)
        else -> person.title
    }

    val loadedConversationID by viewModel.loadedConversationID.collectAsStateWithLifecycle()
    val selectedConversationID by viewModel.selectedPrivateChatPeer.collectAsStateWithLifecycle()
    val openTimeline = remember(peerID) { OpenTimeline() }
    val timeline = openTimeline.update(
        live = privateChats[person.conversationID] ?: privateChats[peerID] ?: emptyList(),
        isLoaded = loadedConversationID?.let { viewModel.isSameConversation(it, peerID) } == true,
        isSelected = selectedConversationID != null
    )
    val messages = timeline.orEmpty()

    // A name in the text has the colour its owner has in this chat.
    val knownMentionPeers = remember(group, person.name, person.identity) {
        group?.members?.map { it.nickname to PeerIdentity.fingerprint(it.fingerprint) }
            ?: listOf(person.name to person.identity)
    }
    val mentionPeerIdentities = rememberMentionPeerIdentities(messages, knownMentionPeers, "dm:$peerID")

    val conversationAvatar: @Composable () -> Unit = {
        PaperSwap(group, alignment = Alignment.Center, contentKey = { it != null }) { shown ->
            if (shown != null) {
                GroupAvatar(
                    name = shown.name,
                    color = person.color,
                    members = groupAvatarMembers(shown.members, myFingerprint, palette),
                    size = 40.dp
                )
            } else {
                ConversationPersonAvatar(person)
            }
        }
    }
    // Live voice runs over Noise sessions on the mesh: with one person, or each group member.
    val walkieTarget = when {
        isGroupConversation -> group?.let {
            WalkieTarget.Group(it.peerID, it.name)
        }
        person.isReachedOverNostr -> null
        else -> WalkieTarget.Direct(
            peerID = peerID,
            meshPeerID = person.meshPeerID ?: peerID,
            displayName = person.name
        )
    }
    if (isPresented && group != null) {
        LaunchedEffect(group.peerID, group.members, connectedPeers) {
            viewModel.prepareGroupLiveVoice(group.peerID)
        }
    }

    if (isPresented) {
        BitchatScreenContainer(
            modifier = Modifier.imePadding()
        ) {
            PrivateChatPage(
                peerID = peerID,
                viewModel = viewModel,
                accessPrompts = accessPrompts,
                group = group,
                isGroupConversation = isGroupConversation,
                person = person,
                title = titleText,
                avatar = conversationAvatar,
                timeline = timeline,
                mentionPeerIdentities = mentionPeerIdentities,
                crewAlerts = crewAlerts,
                walkieTarget = walkieTarget,
                onDismiss = onDismiss,
                onOpenInfo = onOpenInfo,
                onOpenMember = onOpenMember,
                onOpenCrewRadar = { showCrewRadar = true },
                onVerifySecurity = { onShowSecurityVerification(peerID) },
                onOpenWalkieTalkie = onOpenWalkieTalkie
            )
        }
    }
}
