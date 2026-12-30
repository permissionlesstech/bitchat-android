package com.bitchat.watch.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupIds
import com.bitchat.watch.groups.WearGroupRuntime
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.ui.chat.ChatHomePager
import com.bitchat.watch.ui.chat.ChatMenuScreen
import com.bitchat.watch.ui.chat.ChatScreen
import com.bitchat.watch.ui.chat.DmScreen
import com.bitchat.watch.ui.chat.GroupChatScreen
import com.bitchat.watch.ui.chat.GroupInfoScreen
import com.bitchat.watch.ui.chat.OnGroupGone
import com.bitchat.watch.ui.chat.rememberGroup
import com.bitchat.watch.ui.chat.sendPrivateMessage
import com.bitchat.watch.ui.chat.sendPublicMessage
import com.bitchat.watch.ui.crew.CrewRadarScreen
import com.bitchat.watch.ui.people.PeopleScreen
import com.bitchat.watch.ui.people.UserDetailScreen
import com.bitchat.watch.ui.people.VerificationCodeScreen
import com.bitchat.watch.ui.setup.NicknameSetupScreen
import kotlinx.coroutines.launch

/**
 * One screen of the app. [active] is false while it is only revealed behind a swipe: it then
 * renders without claiming the visible conversation, so a cancelled swipe changes nothing.
 */
@Composable
internal fun WearScreenContent(
    screen: WearScreen,
    active: Boolean,
    onNavigate: (WearScreen) -> Unit,
    onBack: () -> Unit,
    onGroupGone: () -> Unit,
    onQuit: () -> Unit,
    onGestureOwned: (Boolean) -> Unit,
) {
    when (screen) {
        is WearScreen.Chat -> {
            var chatOwnsGesture by remember { mutableStateOf(false) }
            // The whole home screen is #mesh: chat and its walkie-talkie both auto-play its live
            // voice. Claimed here, not per page, so paging between them never drops the claim.
            // A copy revealed behind a swipe stays passive, so a cancelled swipe changes nothing.
            if (active) {
                val context = androidx.compose.ui.platform.LocalContext.current
                androidx.compose.runtime.DisposableEffect(Unit) {
                    val liveVoice = com.bitchat.android.features.voice.LiveVoiceManager.getInstance(context)
                    liveVoice.showPublicMesh()
                    onDispose { liveVoice.clearVisibleConversation() }
                }
            }
            ChatHomePager(
                swipeEnabled = !chatOwnsGesture,
                menu = { ChatMenuScreen(onQuit = onQuit) },
                chat = {
                    ChatScreen(
                        onOpenPeople = { onNavigate(WearScreen.People) },
                        onOpenTextInput = { onNavigate(WearScreen.TextInput(null)) },
                        onHorizontalGestureActive = { chatOwnsGesture = it }
                    )
                },
                walkie = { isCurrentPage ->
                    com.bitchat.watch.ui.walkie.WalkieTalkieScreen(
                        target = com.bitchat.android.features.walkie.WalkieTarget.PublicMesh,
                        active = active && isCurrentPage
                    )
                }
            )
        }
        is WearScreen.People -> PeopleScreen(
            onOpenDm = { onNavigate(WearScreen.Dm(it)) },
            onEditNickname = { onNavigate(WearScreen.Nickname) }
        )
        is WearScreen.Nickname -> {
            val mesh = WearMeshService.peek()
            NicknameSetupScreen(
                initialNickname = mesh?.nickname ?: "",
                title = "Nickname",
                subtitle = "Seen by peers",
                confirmLabel = "Save",
                autoFocus = active,
                onConfirm = { name ->
                    mesh?.setNickname(name)
                    onBack()
                }
            )
        }
        is WearScreen.Dm -> if (GroupIds.isGroup(screen.peerID)) {
            GroupChatScreen(
                conversationID = screen.peerID,
                active = active,
                onOpenInfo = { onNavigate(WearScreen.UserDetail(screen.peerID)) },
                onOpenRadar = { onNavigate(WearScreen.CrewRadar(screen.peerID)) },
                onOpenTextInput = { onNavigate(WearScreen.TextInput(screen.peerID)) },
                onGone = onGroupGone,
                onHorizontalGestureActive = onGestureOwned
            )
        } else {
            DmScreen(
                peerID = screen.peerID,
                active = active,
                onOpenUserDetail = { onNavigate(WearScreen.UserDetail(screen.peerID)) },
                onOpenTextInput = { onNavigate(WearScreen.TextInput(screen.peerID)) },
                onHorizontalGestureActive = onGestureOwned
            )
        }
        is WearScreen.UserDetail -> if (GroupIds.isGroup(screen.peerID)) {
            GroupScreen(screen.peerID, active, onGroupGone) { group, myFingerprint ->
                GroupInfoScreen(
                    group = group,
                    myFingerprint = myFingerprint,
                    onOpenRadar = { onNavigate(WearScreen.CrewRadar(screen.peerID)) },
                    onOpenWalkie = { onNavigate(WearScreen.Walkie(screen.peerID)) }
                )
            }
        } else {
            UserDetailScreen(
                peerID = screen.peerID,
                onOpenVerification = { onNavigate(WearScreen.Verification(screen.peerID)) },
                onOpenWalkie = { onNavigate(WearScreen.Walkie(screen.peerID)) }
            )
        }
        is WearScreen.CrewRadar ->
            GroupScreen(screen.conversationID, active, onGroupGone) { group, myFingerprint ->
                CrewRadarScreen(group, myFingerprint, active)
            }
        is WearScreen.Walkie -> if (GroupIds.isGroup(screen.peerID)) {
            GroupScreen(screen.peerID, active, onGroupGone) { group, _ ->
                com.bitchat.watch.ui.walkie.WalkieTalkieScreen(
                    target = remember(group.peerID, group.name) {
                        com.bitchat.android.features.walkie.WalkieTarget.Group(group.peerID, group.name)
                    },
                    active = active
                )
            }
        } else {
            val mesh = WearMeshService.peek()
            com.bitchat.watch.ui.walkie.WalkieTalkieScreen(
                target = com.bitchat.android.features.walkie.WalkieTarget.Direct(
                    peerID = screen.peerID,
                    meshPeerID = screen.peerID,
                    displayName = mesh?.getPeerNickname(screen.peerID) ?: screen.peerID.take(8)
                ),
                active = active
            )
        }
        is WearScreen.Verification -> VerificationCodeScreen(peerID = screen.peerID)
        is WearScreen.TextInput -> {
            val mesh = WearMeshService.peek()
            val group = screen.peerID?.takeIf(GroupIds::isGroup)?.let { rememberGroup(it) }
            val runtime = WearGroupRuntime.peek()
            val recipient = group?.name ?: screen.peerID?.let { peerID ->
                mesh?.getPeerNickname(peerID) ?: peerID.take(8)
            }
            com.bitchat.watch.ui.chat.TextInputScreen(
                recipient = recipient,
                autoFocus = active,
                onSend = { text ->
                    mesh?.let { m ->
                        if (screen.peerID == null) {
                            sendPublicMessage(m, text)
                        } else if (GroupIds.isGroup(screen.peerID)) {
                            m.serviceScope.launch { runtime?.send(text, screen.peerID) }
                        } else {
                            val nick = m.getPeerNickname(screen.peerID) ?: screen.peerID
                            sendPrivateMessage(m, screen.peerID, nick, text)
                        }
                    }
                    onBack()
                }
            )
        }
    }
}

/** A screen of the group [conversationID], which closes once we are no longer in it. */
@Composable
private fun GroupScreen(
    conversationID: String,
    active: Boolean,
    onGone: () -> Unit,
    content: @Composable (group: BitchatGroup, myFingerprint: String) -> Unit
) {
    val group = rememberGroup(conversationID)
    if (active) OnGroupGone(conversationID, onGone)
    // While leaving, and while the groups load after a restart, there is nothing to show.
    if (group != null) {
        content(group, WearMeshService.peek()?.getIdentityFingerprint().orEmpty())
    }
}
