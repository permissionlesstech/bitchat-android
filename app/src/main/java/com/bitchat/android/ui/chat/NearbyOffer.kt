package com.bitchat.android.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.NearbyStatus
import com.bitchat.android.ui.theme.BitchatMotion

/**
 * Nearby chat, offered right where its messages would be: a card while the timeline is empty,
 * a slim banner once there is something to read or the user has said "not now".
 */
internal class NearbyOffer(
    val nearbySwitch: NearbySwitch,
    /** Held through the exit animation, when the status already reads as resolved. */
    val shownStatus: NearbyStatus,
    val showsCard: Boolean,
    val showsBanner: Boolean,
)

@Composable
internal fun rememberNearbyOffer(
    accessPrompts: AccessPromptsViewModel,
    timeline: ChatTimeline,
    hasMessages: Boolean,
): NearbyOffer {
    val access by accessPrompts.state.collectAsStateWithLifecycle()
    val nearbySwitch = rememberNearbySwitch(accessPrompts, access.nearby)
    // The welcome ended on "Turn on nearby chat": ask right away, over the card that explains it.
    val nearbyRequested by accessPrompts.nearbyRequested.collectAsStateWithLifecycle()
    LaunchedEffect(nearbyRequested) {
        if (nearbyRequested && accessPrompts.takeNearbyRequest() && access.nearby != NearbyStatus.READY) {
            nearbySwitch.turnOn()
        }
    }
    val nearbyMissing = access.nearby != NearbyStatus.READY && !timeline.isLocation
    val showsBanner = nearbyMissing && (access.nearbyMinimized || hasMessages)
    LifecycleResumeEffect(accessPrompts) {
        accessPrompts.refresh()
        onPauseOrDispose { }
    }
    var shownStatus by remember { mutableStateOf(access.nearby) }
    if (nearbyMissing) shownStatus = access.nearby
    return NearbyOffer(
        nearbySwitch = nearbySwitch,
        shownStatus = shownStatus,
        showsCard = nearbyMissing && !showsBanner,
        showsBanner = showsBanner,
    )
}

/** Goes above the list, which would otherwise take its touches and hide it from TalkBack. */
@Composable
internal fun NearbyOfferCard(offer: NearbyOffer, contentPadding: PaddingValues, onNotNow: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().padding(contentPadding),
        contentAlignment = Alignment.Center
    ) {
        AnimatedVisibility(
            visible = offer.showsCard,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS))
        ) {
            NearbyCard(
                status = offer.shownStatus,
                nearbySwitch = offer.nearbySwitch,
                onNotNow = onNotNow,
                modifier = Modifier.padding(vertical = 12.dp)
            )
        }
    }
}

@Composable
internal fun NearbyOfferBanner(offer: NearbyOffer, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = offer.showsBanner,
        modifier = modifier,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically(),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically()
    ) {
        NearbyBanner(status = offer.shownStatus, nearbySwitch = offer.nearbySwitch)
    }
}
