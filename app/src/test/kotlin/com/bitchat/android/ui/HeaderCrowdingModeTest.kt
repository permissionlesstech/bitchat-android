package com.bitchat.android.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class HeaderCrowdingModeTest {

    @Test
    fun accountsForIncreasedFontScale() {
        assertEquals(HeaderCrowdingMode.Full, headerCrowdingMode(412.dp, fontScale = 1.0f))
        assertEquals(HeaderCrowdingMode.HideJoinedChannelCount, headerCrowdingMode(412.dp, fontScale = 1.1f))
        assertEquals(HeaderCrowdingMode.IconOnlyLocationChannel, headerCrowdingMode(412.dp, fontScale = 1.25f))
    }

    @Test
    fun `pill drops its labels when the nickname has no room`() {
        fun mode(nickname: Int) = headerCrowdingMode(
            availableWidth = 412.dp,
            nicknameWidth = nickname.dp,
            actionsWidth = 180.dp,
            channelLabelWidth = 40.dp,
            joinedCountWidth = 30.dp,
        )
        assertEquals(HeaderCrowdingMode.Full, mode(nickname = 60))
        assertEquals(HeaderCrowdingMode.HideJoinedChannelCount, mode(nickname = 90))
        assertEquals(HeaderCrowdingMode.IconOnlyLocationChannel, mode(nickname = 400))
    }
}
