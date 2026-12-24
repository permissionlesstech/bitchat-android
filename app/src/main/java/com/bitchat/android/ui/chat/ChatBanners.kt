package com.bitchat.android.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.bitchat.android.ui.notices.Notice
import com.bitchat.android.ui.notices.NoticeStrip
import com.bitchat.android.ui.theme.BitchatMotion

/** What slides in under the header: the way to nearby chat, and notices that were not seen yet. */
@Composable
internal fun ChatBanners(
    nearbyOffer: NearbyOffer,
    timeline: ChatTimeline,
    newNotices: List<Notice>,
    onOpenNotices: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Notices are announced in the chat they belong to, the nearby one.
    val showNoticeStrip = newNotices.isNotEmpty() && timeline.isMesh
    // Held through the exit animation, when they have already been seen.
    var shownNotices by remember { mutableStateOf(newNotices) }
    if (newNotices.isNotEmpty()) shownNotices = newNotices

    Column(modifier) {
        val enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically()
        val exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically()
        AnimatedVisibility(visible = nearbyOffer.showsBanner, enter = enter, exit = exit) {
            NearbyBanner(status = nearbyOffer.shownStatus, nearbySwitch = nearbyOffer.nearbySwitch)
        }
        AnimatedVisibility(visible = showNoticeStrip, enter = enter, exit = exit) {
            NoticeStrip(new = shownNotices, onOpen = onOpenNotices)
        }
    }
}
