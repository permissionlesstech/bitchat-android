package com.bitchat.watch.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.ui.chat.ChatHomePager
import com.bitchat.watch.ui.chat.ChatMenuScreen
import com.bitchat.watch.ui.chat.ChatScreen
import com.bitchat.watch.ui.chat.DmScreen
import com.bitchat.watch.ui.chat.sendPrivateMessage
import com.bitchat.watch.ui.chat.sendPublicMessage
import com.bitchat.watch.ui.people.PeopleScreen
import com.bitchat.watch.ui.people.UserDetailScreen
import com.bitchat.watch.ui.people.VerificationCodeScreen
import com.bitchat.watch.ui.setup.NicknameSetupScreen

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
        is WearScreen.Dm -> DmScreen(
            peerID = screen.peerID,
            active = active,
            onOpenUserDetail = { onNavigate(WearScreen.UserDetail(screen.peerID)) },
            onOpenTextInput = { onNavigate(WearScreen.TextInput(screen.peerID)) },
            onHorizontalGestureActive = onGestureOwned
        )
        is WearScreen.UserDetail -> UserDetailScreen(
            peerID = screen.peerID,
            onOpenVerification = { onNavigate(WearScreen.Verification(screen.peerID)) },
            onOpenWalkie = { onNavigate(WearScreen.Walkie(screen.peerID)) }
        )
        is WearScreen.Walkie -> {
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
            val recipient = screen.peerID?.let { peerID ->
                mesh?.getPeerNickname(peerID) ?: peerID.take(8)
            }
            com.bitchat.watch.ui.chat.TextInputScreen(
                recipient = recipient,
                autoFocus = active,
                onSend = { text ->
                    mesh?.let { m ->
                        if (screen.peerID == null) {
                            sendPublicMessage(m, text)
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
