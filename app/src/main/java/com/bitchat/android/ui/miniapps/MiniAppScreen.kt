package com.bitchat.android.ui.miniapps

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperProgressBar
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.miniapps.MiniAppSurroundings
import com.bitchat.android.miniapps.MiniApps
import com.bitchat.android.model.MiniAppInvite
import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.ChatViewModel
import com.bitchat.android.ui.ConversationHeader
import com.bitchat.android.ui.ConversationHeaderAction
import com.bitchat.android.ui.ConversationPerson
import com.bitchat.android.ui.HeaderIconSize
import com.bitchat.android.ui.ReachKind
import com.bitchat.android.ui.personReach
import com.bitchat.android.ui.rememberConversationPerson
import com.bitchat.android.ui.rememberIsTakingTooLong
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette

/** What stands where the app goes. */
private sealed interface AppStage {
    data object Loading : AppStage
    class Running(val content: ByteArray, val script: String) : AppStage
    /** Nobody who has the app could be reached. */
    data object Unavailable : AppStage
    /** Made for a later version of BitChat. */
    data object NeedsUpdate : AppStage
    /** The installed web engine is too old to keep an app apart. */
    data object OldEngine : AppStage
    /** We are not in the chat any more. */
    data object Left : AppStage
    data object Stopped : AppStage
}

/** Whether what the app sends waits, because the other person of a chat for two can't be reached. */
internal fun isOutOfReach(conversationID: String, person: ConversationPerson, isNostrConnected: Boolean): Boolean =
    !GroupIds.isGroup(conversationID) && personReach(
        isConnected = person.isConnected,
        isReachedOverNostr = person.isReachedOverNostr,
        sessionState = person.sessionState,
        canFallBackToNostr = person.hasNostrFallback && isNostrConnected
    ) == ReachKind.PersonAway

/** One mini app that a private chat has open together. */
@Composable
internal fun MiniAppScreen(
    conversationID: String,
    inviteText: String,
    /** Sender ID of whoever sent the invite, or null if we did. */
    host: String?,
    viewModel: ChatViewModel,
    onDismiss: () -> Unit,
    onLeft: () -> Unit
) {
    val currentOnLeft by rememberUpdatedState(onLeft)
    DisposableEffect(conversationID) { onDispose { currentOnLeft() } }

    val invite = remember(inviteText) { MiniAppInvite.parse(inviteText) }
    val person = rememberConversationPerson(conversationID, viewModel)
    val appConversation = miniAppConversationOf(conversationID, person)
    val isNostrConnected by viewModel.isNostrConnected.collectAsStateWithLifecycle()
    val apps by viewModel.miniApps.apps.collectAsStateWithLifecycle()
    var attempt by remember { mutableIntStateOf(0) }
    var stage by remember { mutableStateOf<AppStage>(AppStage.Loading) }
    var progress by remember { mutableStateOf<Float?>(null) }
    val isSlow = rememberIsTakingTooLong(
        isWaiting = stage == AppStage.Loading, patienceMs = PATIENCE_MS, attempt = attempt to progress
    )
    val context = LocalContext.current
    var here by remember { mutableIntStateOf(0) }
    val sound = viewModel.miniApps.sound
    val hasSound by sound.isOn.collectAsStateWithLifecycle()

    LaunchedEffect(invite, appConversation, attempt) {
        progress = null
        stage = when {
            invite == null || !invite.isSupported -> AppStage.NeedsUpdate
            !MiniAppSandbox.isSupported -> AppStage.OldEngine
            else -> AppStage.Loading
        }
        // Without a conversation the person is still being looked up.
        if (stage != AppStage.Loading || invite == null || appConversation == null) return@LaunchedEffect
        MiniAppSandbox.cutOff()
        val script = MiniAppSandbox.script(context)
        viewModel.miniApps.fetch(
            conversationID = appConversation,
            invite = invite,
            hostSender = host,
            onProgress = { progress = it },
            onResult = { content -> stage = content?.let { AppStage.Running(it, script) } ?: AppStage.Unavailable }
        )
    }
    DisposableEffect(Unit) { onDispose { viewModel.miniApps.cancelFetch() } }

    BitchatScreenContainer {
        Column(Modifier.fillMaxSize().imePadding()) {
            ConversationHeader(
                navigation = { BackButton(onClick = onDismiss, modifier = Modifier.padding(end = 2.dp)) },
                leading = { MiniAppIcon(invite?.icon.orEmpty(), size = 40.dp) },
                title = apps.firstOrNull { it.hashHex == invite?.appHex }?.shownName() ?: invite?.name ?: stringResource(R.string.mini_app),
                subtitle = when {
                    stage !is AppStage.Running -> null
                    // Whoever dropped out may still count as here for a while, but nothing gets to them.
                    isOutOfReach(conversationID, person, isNostrConnected) -> stringResource(R.string.composer_reach_waiting)
                    here > 1 -> pluralStringResource(R.plurals.mini_app_here, here, here)
                    else -> stringResource(R.string.mini_app_alone)
                }
            ) {
                ConversationHeaderAction(
                    onClick = { sound.set(!hasSound) },
                    contentDescription = stringResource(if (hasSound) R.string.cd_mute else R.string.cd_unmute)
                ) { HeaderIcon(if (hasSound) PaperIcons.Volume else PaperIcons.VolumeOff) }
            }
            PaperSwap(stage, modifier = Modifier.weight(1f).fillMaxWidth()) { shown ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (shown is AppStage.Running && invite != null && appConversation != null) {
                        RunningApp(
                            content = shown.content,
                            script = shown.script,
                            conversationID = appConversation,
                            invite = invite,
                            host = host,
                            miniApps = viewModel.miniApps,
                            hasSound = hasSound,
                            onPlayers = { here = it },
                            onLeft = { stage = AppStage.Left },
                            onStopped = { stage = AppStage.Stopped }
                        )
                    } else {
                        StageNote(shown, progress, isSlow, onRetry = { attempt += 1 })
                    }
                }
            }
        }
    }
}

@Composable
private fun HeaderIcon(icon: ImageVector) = Icon(
    icon,
    contentDescription = null,
    modifier = Modifier.size(HeaderIconSize),
    tint = LocalPaperPalette.current.ink
)

@Composable
private fun StageNote(stage: AppStage, progress: Float?, isSlow: Boolean, onRetry: () -> Unit) {
    val title: Int
    val body: Int
    when (stage) {
        AppStage.Loading, is AppStage.Running -> {
            title = R.string.mini_app_loading
            body = if (isSlow) R.string.mini_app_unavailable_hint else R.string.mini_app_loading_hint
        }
        AppStage.Unavailable -> {
            title = R.string.mini_app_unavailable
            body = R.string.mini_app_unavailable_hint
        }
        AppStage.NeedsUpdate -> {
            title = R.string.mini_app_needs_update
            body = R.string.mini_app_needs_update_hint
        }
        AppStage.OldEngine -> {
            title = R.string.mini_app_old_engine
            body = R.string.mini_app_old_engine_hint
        }
        AppStage.Left -> {
            title = R.string.mini_app_left
            body = R.string.mini_app_left_hint
        }
        AppStage.Stopped -> {
            title = R.string.mini_app_stopped
            body = R.string.mini_app_stopped_hint
        }
    }
    val canRetry = stage == AppStage.Unavailable || stage == AppStage.Stopped ||
        stage == AppStage.Loading && isSlow
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        PaperEmptyState(
            icon = PaperIcons.Gamepad,
            title = stringResource(title),
            body = stringResource(body),
            loading = stage == AppStage.Loading && progress == null,
            action = if (canRetry) {
                { PaperButton(text = stringResource(R.string.try_again), onClick = onRetry) }
            } else {
                null
            }
        )
        PaperReveal(progress.takeIf { stage == AppStage.Loading }) {
            PaperProgressBar(fraction = it, modifier = Modifier.widthIn(max = 220.dp))
        }
    }
}

@Composable
private fun RunningApp(
    content: ByteArray,
    script: String,
    conversationID: String,
    invite: MiniAppInvite,
    host: String?,
    miniApps: MiniApps,
    hasSound: Boolean,
    onPlayers: (here: Int) -> Unit,
    onLeft: () -> Unit,
    onStopped: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    val surroundings = remember(palette, language, hasSound) { surroundingsOf(palette, language, hasSound) }
    val hapticView = LocalView.current
    val page = remember(content) { arrayOfNulls<MiniAppWebView>(1) }
    // The button in the header always leaves, whatever the page says.
    var isBackHeld by remember(content) { mutableStateOf(false) }
    BackHandler(enabled = isBackHeld) {
        isBackHeld = false
        miniApps.goBack(page)
    }

    DisposableEffect(content, conversationID) {
        miniApps.open(
            owner = page,
            conversationID = conversationID,
            invite = invite,
            hostSender = host,
            surroundings = surroundings,
            onPlayers = onPlayers,
            onHoldBack = { isBackHeld = it },
            haptic = { kind -> hapticView.performHapticFeedback(hapticOf(kind)) },
            emit = { json -> page[0]?.send(json) },
            onRefused = onLeft,
            onUnreadable = onStopped
        )
        onDispose { miniApps.close(page) }
    }
    LaunchedEffect(surroundings) {
        page[0]?.setSound(surroundings.hasSound)
        miniApps.onSurroundingsChanged(page, surroundings)
    }
    // Not when paused: next to another app or under a dialog it is still on screen.
    LifecycleStartEffect(content) {
        page[0]?.setOnScreen(true)
        miniApps.setOnScreen(page, true)
        onStopOrDispose {
            page[0]?.setOnScreen(false)
            miniApps.setOnScreen(page, false)
        }
    }

    key(content) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                MiniAppWebView(
                    context = context,
                    content = content,
                    script = script,
                    background = palette.paper.toArgb(),
                    onMessage = { miniApps.onPageMessage(page, it) },
                    onStopped = {
                        page[0] = null
                        onStopped()
                    }
                ).also {
                    it.layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    page[0] = it
                    it.setSound(hasSound)
                    it.start()
                }
            },
            onRelease = {
                if (page[0] === it) page[0] = null
                it.stopLoading()
                it.destroy()
            }
        )
    }
}

private const val PATIENCE_MS = 15_000L

private fun surroundingsOf(palette: PaperPalette, language: String, hasSound: Boolean): MiniAppSurroundings {
    fun css(color: Color) = MiniAppSandbox.css(color.toArgb())
    return MiniAppSurroundings(
        language = language,
        isDark = palette.isDark,
        hasSound = hasSound,
        colors = mapOf(
            "page" to css(palette.paper),
            "card" to css(palette.card),
            "sunken" to css(palette.sunken),
            "line" to css(palette.hairline),
            "ink" to css(palette.ink),
            "muted" to css(palette.inkMuted),
            "faint" to css(palette.inkFaint),
            "action" to css(palette.action),
            "on-action" to css(palette.onAction),
            "green" to css(palette.accentGreen),
            "orange" to css(palette.accentOrange),
            "red" to css(palette.accentRed)
        )
    )
}

private fun hapticOf(kind: String): Int = when {
    Build.VERSION.SDK_INT < Build.VERSION_CODES.R || kind == "tap" -> HapticFeedbackConstants.VIRTUAL_KEY
    kind == "success" -> HapticFeedbackConstants.CONFIRM
    kind == "error" -> HapticFeedbackConstants.REJECT
    else -> HapticFeedbackConstants.VIRTUAL_KEY
}
