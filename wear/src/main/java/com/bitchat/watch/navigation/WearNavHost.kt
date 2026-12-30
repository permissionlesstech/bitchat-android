package com.bitchat.watch.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.LocalReduceMotion
import androidx.wear.compose.foundation.SwipeToDismissKeys
import androidx.wear.compose.foundation.rememberSwipeToDismissBoxState
import androidx.wear.compose.material3.SwipeToDismissBox
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.watch.ui.wearTween
import kotlinx.coroutines.flow.collectLatest

/** Shows the current screen, opens what a launch asks for, and goes back by swipe or button. */
@Composable
internal fun WearNavHost(
    launchRequest: WearLaunchRequest?,
    onQuit: () -> Unit,
    onLaunchRequestHandled: (Long) -> Unit
) {
    val navigation = rememberSaveable(saver = WearNavigationState.Saver) {
        WearNavigationState()
    }
    // How the current screen was reached decides its transition: a push zooms in, a back
    // zooms out, and a completed swipe has already animated, so it must not animate twice.
    var lastMove by remember { mutableStateOf(WearNavMove.Push) }
    // A screen that owns a horizontal drag (push-to-talk, image viewer) disables the swipe.
    var screenOwnsGesture by remember { mutableStateOf(false) }
    fun push(to: WearScreen) {
        lastMove = WearNavMove.Push
        navigation.navigate(to)
    }
    fun back(move: WearNavMove = WearNavMove.Back) {
        lastMove = move
        navigation.goBack()
    }

    BackHandler(enabled = navigation.canGoBack) { back() }

    LaunchedEffect(launchRequest) {
        launchRequest?.let { request ->
            lastMove = WearNavMove.Push
            when (val target = request.target) {
                WearLaunchTarget.Chat -> navigation.openChat()
                is WearLaunchTarget.Dm -> navigation.openDmFromNotification(target.peerID)
                is WearLaunchTarget.CrewRadar ->
                    navigation.openCrewRadarFromNotification(target.conversationID)
            }
            onLaunchRequestHandled(request.id)
        }
    }
    LaunchedEffect(navigation.screen) { screenOwnsGesture = false }

    val previous = navigation.previousScreen
    val swipeState = rememberSwipeToDismissBoxState()
    // The app clock does not travel with the screen; fade it as the swipe begins so it never
    // sits over the header of the screen being revealed.
    val timeTextAlpha = LocalTimeTextAlpha.current
    val swipeFadeDistance = with(LocalDensity.current) { 48.dp.toPx() }
    val timeTextSpec = wearTween<Float>(BitchatMotion.STANDARD_MS)
    LaunchedEffect(swipeState, timeTextSpec) {
        snapshotFlow { swipeState.offset }.collectLatest { offset ->
            val alpha =
                if (offset.isNaN()) 1f else (1f - offset / swipeFadeDistance).coerceIn(0f, 1f)
            // A completed swipe puts the offset back in one frame; the clock then eases in.
            if (alpha == 1f && timeTextAlpha.floatValue < 1f) {
                animate(timeTextAlpha.floatValue, 1f, animationSpec = timeTextSpec) { value, _ ->
                    timeTextAlpha.floatValue = value
                }
            } else {
                timeTextAlpha.floatValue = alpha
            }
        }
    }
    // Native Wear back: the screen follows the finger and reveals the one underneath, instead
    // of the system gesture firing a crossfade only after the finger lifts.
    SwipeToDismissBox(
        onDismissed = { back(WearNavMove.Swipe) },
        state = swipeState,
        backgroundKey = previous?.let(WearNavigationState::keyOf)
            ?: SwipeToDismissKeys.Background,
        contentKey = WearNavigationState.keyOf(navigation.screen),
        userSwipeEnabled = previous != null && !screenOwnsGesture,
    ) { isBackground ->
        // Background and foreground go through this one call site on purpose: the box keeps
        // each screen's saved state under its key, and an identical composition path lets the
        // revealed screen keep its scroll position when it becomes the foreground.
        val screen = if (isBackground) previous else navigation.screen
        if (screen != null) {
            ScreenEntrance(
                key = WearNavigationState.keyOf(screen),
                move = if (isBackground) WearNavMove.Swipe else lastMove
            ) {
                WearScreenContent(
                    screen = screen,
                    active = !isBackground,
                    onNavigate = if (isBackground) { _ -> } else ::push,
                    onBack = if (isBackground) { {} } else { { back() } },
                    onGroupGone = {
                        lastMove = WearNavMove.Back
                        navigation.openChat()
                    },
                    onQuit = onQuit,
                    onGestureOwned = if (isBackground) { _ -> } else { owned ->
                        screenOwnsGesture = owned
                    }
                )
            }
        }
    }
}

/**
 * Plays the arrival of a screen once, when [key] first appears: a push zooms in from slightly
 * small, a back settles from slightly large, and a swipe-revealed screen is already in place.
 * Only the incoming screen animates, so two screens are never seen through each other.
 */
@Composable
internal fun ScreenEntrance(key: String, move: WearNavMove, content: @Composable () -> Unit) {
    val reduceMotion = LocalReduceMotion.current
    val progress =
        remember(key) { Animatable(if (move == WearNavMove.Swipe || reduceMotion) 1f else 0f) }
    LaunchedEffect(key) {
        progress.animateTo(1f, tween(BitchatMotion.EMPHASIZED_MS, easing = WearEnterEasing))
    }
    val fromScale = if (move == WearNavMove.Back) 1.06f else 0.92f
    Box(
        modifier = Modifier.graphicsLayer {
            val p = progress.value
            alpha = p
            val scale = fromScale + (1f - fromScale) * p
            scaleX = scale
            scaleY = scale
        }
    ) {
        content()
    }
}

/** Fades the app-wide TimeText while a screen is being swiped away. */
internal val LocalTimeTextAlpha = staticCompositionLocalOf { mutableFloatStateOf(1f) }

internal enum class WearNavMove { Push, Back, Swipe }

/** Material's emphasized-decelerate curve: quick to arrive, gentle to settle. */
private val WearEnterEasing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
