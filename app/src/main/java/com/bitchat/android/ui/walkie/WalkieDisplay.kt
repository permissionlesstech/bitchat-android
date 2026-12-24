package com.bitchat.android.ui.walkie

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.NearbyStatus
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette

/** How much shows of the picture for when no one is in range: the radar, and the words under it. */
@Immutable
internal data class WalkieEmptyRange(val radar: State<Float>, val words: State<Float>)

/** While no one is in range the screen is a radar; it steps back behind anything on the tape. */
@Composable
internal fun animateEmptyRange(
    alone: Boolean,
    isTransmitting: Boolean,
    hold: WalkieHoldState,
    tape: WalkieTape,
    river: WalkieRiverBuffer,
    accessPrompts: AccessPromptsViewModel
): WalkieEmptyRange {
    val tapeShowing by remember(river) { derivedStateOf { tape.isShowing(river) } }
    val access by accessPrompts.state.collectAsStateWithLifecycle()
    // With nearby chat off nothing is being looked for, and the card above says so.
    val isSearching = alone && access.nearby == NearbyStatus.READY
    val radarTarget = when {
        !isSearching -> 0f
        isTransmitting || tapeShowing -> 0.12f
        else -> 1f
    }
    val radar = animateFloatAsState(radarTarget, tween(600, easing = FastOutSlowInEasing), label = "walkieRadarAlpha")
    val showAloneCopy = isSearching && !isTransmitting && !tapeShowing && hold.outcome == null
    val words = animateFloatAsState(
        targetValue = if (showAloneCopy) 1f else 0f,
        animationSpec = tween(if (showAloneCopy) 420 else 180, easing = FastOutSlowInEasing),
        label = "walkieAloneCopy"
    )
    return WalkieEmptyRange(radar, words)
}

/** The instrument screen with everything on it: the status line, the tape, and the empty range. */
@Composable
internal fun WalkieDisplay(
    line: WalkieStatusLine,
    tape: WalkieTape,
    river: WalkieRiverBuffer,
    styleOf: (String) -> RiverVoiceStyle?,
    nowColor: State<Color>,
    emptyRange: WalkieEmptyRange,
    colors: WalkieDeckColors,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val radarAlpha by emptyRange.radar
    val aloneShown by emptyRange.words
    var aloneCopyHeight by remember { mutableIntStateOf(0) }
    WalkieScreen(colors = colors, modifier = modifier) {
        if (radarAlpha > 0.01f) {
            WalkieRadar(
                alpha = { radarAlpha },
                beam = palette.instrument,
                you = palette.accentOrange,
                isFlat = colors.isFlat,
                modifier = Modifier.fillMaxSize(),
                wordsHeight = { aloneCopyHeight }
            )
        }
        Column(Modifier.fillMaxSize()) {
            ScreenStatus(headline = line.headline, lamp = line.lamp, end = line.end)
            Crossfade(
                targetState = river,
                animationSpec = tween(BitchatMotion.STANDARD_MS),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                label = "walkieRiver"
            ) { shown ->
                WalkieRiver(
                    buffer = shown,
                    styleOf = styleOf,
                    frameTimeMs = { tape.frameMs },
                    nowColor = { nowColor.value },
                    colors = colors,
                    modifier = Modifier.fillMaxSize(),
                    idleAlpha = { 1f - radarAlpha * 0.85f }
                )
            }
        }
        if (aloneShown > 0.01f) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { aloneCopyHeight = it.height }
                    .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 16.dp)
                    .graphicsLayer {
                        alpha = aloneShown
                        translationY = (1f - aloneShown) * 12.dp.toPx()
                    }
            ) {
                AloneCopy()
            }
        }
    }
}
