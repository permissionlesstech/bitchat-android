package com.bitchat.android.navigation

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation3.ui.NavDisplay
import com.bitchat.android.ui.theme.BitchatMotion

/**
 * Navigation 3 screen transitions with RTL mirroring and root-swap crossfade.
 */
object ScreenTransitions {

    private const val ENTER_MS = BitchatMotion.EMPHASIZED_MS
    private const val EXIT_MS = BitchatMotion.STANDARD_MS

    fun push(layoutDirection: LayoutDirection): ContentTransform {
        val sign = directionSign(layoutDirection)
        // Keep the top pushed page opaque and above the exiting screen so the two full-screen
        // surfaces never double-expose through each other mid-slide.
        return ContentTransform(
            targetContentEnter = slideInHorizontally(
                animationSpec = tween(ENTER_MS, easing = FastOutSlowInEasing),
                initialOffsetX = { width -> sign * width }
            ),
            initialContentExit = slideOutHorizontally(
                animationSpec = tween(ENTER_MS, easing = FastOutSlowInEasing),
                targetOffsetX = { width -> -sign * (width / 4) }
            ) + fadeOut(
                animationSpec = tween(ENTER_MS, easing = FastOutSlowInEasing),
                targetAlpha = 0.88f
            ),
            targetContentZIndex = 1f,
        )
    }

    fun pop(layoutDirection: LayoutDirection): ContentTransform {
        val sign = directionSign(layoutDirection)
        // Exiting top page stays opaque above the returning page as it slides away.
        return ContentTransform(
            targetContentEnter = slideInHorizontally(
                animationSpec = tween(ENTER_MS, easing = FastOutSlowInEasing),
                initialOffsetX = { width -> -sign * (width / 4) }
            ) + fadeIn(
                animationSpec = tween(ENTER_MS, easing = FastOutSlowInEasing),
                initialAlpha = 0.88f
            ),
            initialContentExit = slideOutHorizontally(
                animationSpec = tween(ENTER_MS, easing = FastOutSlowInEasing),
                targetOffsetX = { width -> sign * width }
            ),
            targetContentZIndex = -1f,
        )
    }

    fun rootFade(): ContentTransform =
        fadeIn(tween(EXIT_MS)) togetherWith fadeOut(tween(EXIT_MS))

    fun rootMetadata(): Map<String, Any> =
        NavDisplay.transitionSpec { rootFade() } +
            NavDisplay.popTransitionSpec { rootFade() } +
            NavDisplay.predictivePopTransitionSpec { rootFade() }

    internal fun directionSign(layoutDirection: LayoutDirection): Int =
        if (layoutDirection == LayoutDirection.Rtl) -1 else 1
}
