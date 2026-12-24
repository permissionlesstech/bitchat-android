package com.bitchat.android.chat

import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.language.EnglishStrings
import com.bitchat.android.conversations.AppStateStore
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.kotlin.mock

class ChannelManagerGeohashSwitchTest {

    @Test
    fun `switching out of classic channel for geohash selection preserves selectedLocationChannel`() {
        val testScope = TestScope()
        val state = ChatState(testScope, AppStateStore)
        val geohash = ChannelID.Location(GeohashChannel(GeohashChannelLevel.CITY, "9q8yy"))
        var meshLocationResetCount = 0

        val manager = ChannelManager(
            state = state,
            messageManager = mock(),
            dataManager = mock(),
            coroutineScope = testScope,
            onSwitchToMeshLocation = { meshLocationResetCount++ },
            strings = EnglishStrings
        )

        manager.switchToChannel("#test")
        assertEquals("#test", state.getCurrentChannelValue())
        assertEquals(1, meshLocationResetCount)

        state.setSelectedLocationChannel(geohash)
        manager.switchToChannel(null, switchToMeshLocation = false)

        assertNull(state.getCurrentChannelValue())
        assertEquals(geohash, state.selectedLocationChannel.value)
        assertEquals(
            "Stepping out of #channel for a geohash switch must not reset LocationChannelManager back to Mesh",
            1,
            meshLocationResetCount
        )
    }
}
