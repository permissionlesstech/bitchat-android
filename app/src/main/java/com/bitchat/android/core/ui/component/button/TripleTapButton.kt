package com.bitchat.android.core.ui.component.button

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.bitchat.android.ui.rememberPressScale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

private val MultiClickThreshold = 300.milliseconds

/** A round button that tells one tap from three quick ones. A single tap waits out the threshold. */
@Composable
fun TripleTapButton(
    onClick: () -> Unit,
    onTripleClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var tapCount by remember { mutableIntStateOf(0) }
    var resetJob by remember { mutableStateOf<Job?>(null) }
    val coroutineScope = rememberCoroutineScope()
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnTripleClick by rememberUpdatedState(onTripleClick)

    val interactionSource = remember { MutableInteractionSource() }
    val pressScale = rememberPressScale(interactionSource)

    // A plain Box rather than an IconButton: IconButton insists on drawing a ripple, which was the
    // only press background left in the header once every other control moved to scale-only
    // feedback.
    Box(
        modifier = modifier
            .clip(CircleShape)
            .semantics { this.contentDescription = contentDescription }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button
            ) {
                tapCount += 1
                resetJob?.cancel()

                if (tapCount == 3) {
                    tapCount = 0
                    resetJob = null
                    currentOnTripleClick()
                } else {
                    resetJob = coroutineScope.launch {
                        delay(MultiClickThreshold)
                        if (tapCount == 1) {
                            currentOnClick()
                        }
                        tapCount = 0
                        resetJob = null
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(modifier = Modifier.scale(pressScale)) { content() }
    }
}
