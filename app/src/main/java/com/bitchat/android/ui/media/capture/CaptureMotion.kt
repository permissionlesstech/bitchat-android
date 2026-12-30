package com.bitchat.android.ui.media.capture

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import com.bitchat.android.ui.theme.BitchatMotion

/** How the sheet moves: the tray rises, the tile morphs into the stage, and all of it fades on close. */
@Stable
internal class CaptureMotion(private val startInCamera: Boolean) {
    /** From 0, the tray, to 1, the camera filling the screen. */
    val progress = Animatable(if (startInCamera) 1f else 0f)
    val sheetIn = Animatable(0f)
    val sheetDrag = Animatable(0f)
    val contentAlpha = Animatable(if (startInCamera) 0f else 1f)
    val flash = Animatable(0f)

    suspend fun enter() {
        if (startInCamera) {
            contentAlpha.animateTo(1f, tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing))
        } else {
            sheetIn.animateTo(1f, spring(dampingRatio = 0.9f, stiffness = 520f))
        }
    }

    suspend fun expand(expanded: Boolean) {
        progress.animateTo(if (expanded) 1f else 0f, spring(dampingRatio = 0.86f, stiffness = 380f))
    }

    suspend fun leave() {
        if (progress.value < 0.5f) {
            sheetIn.animateTo(0f, tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing))
        } else {
            contentAlpha.animateTo(0f, tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing))
        }
    }

    suspend fun flashOnce() {
        flash.snapTo(0.85f)
        flash.animateTo(0f, tween(280, easing = FastOutSlowInEasing))
    }
}
