package com.bitchat.android.ui

import android.app.Application
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.nostr.GeohashAliasRegistry
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.nostr.GeohashParticipantStore
import com.bitchat.android.nostr.NostrBackgroundRuntime
import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.services.TestMeshStores
import com.bitchat.android.spam.SpamFilter
import dagger.Lazy
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The screen shows the classic channel when one is current and a send goes to the location
 * channel when one is selected, so the two are never set together: selecting a location channel,
 * from anywhere, steps out of the classic channel without leaving it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class GeohashSessionChannelSelectionTest {

    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(scheduler)
    private val application: Application = RuntimeEnvironment.getApplication()
    // What the location channel manager says is selected; every selector ends up here.
    private val selected = MutableStateFlow<ChannelID>(ChannelID.Mesh)
    // Synthetic channel near the coordinate origin; no location provider or relay is used.
    private val location = ChannelID.Location(GeohashChannel(GeohashChannelLevel.CITY, "s0000"))
    private lateinit var stateScope: CoroutineScope
    private lateinit var identityScope: CoroutineScope
    private lateinit var state: ChatState
    private lateinit var session: GeohashSession

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        stateScope = CoroutineScope(SupervisorJob() + dispatcher)
        identityScope = CoroutineScope(SupervisorJob() + dispatcher)
        state = ChatState(stateScope, TestMeshStores(application).appStateStore)
        val locationChannels = mock<LocationChannelManager> {
            on { selectedChannel } doReturn selected
            on { teleported } doReturn MutableStateFlow(false)
            on { canUseSelectedLocationChannel(any()) } doReturn true
        }
        session = GeohashSession(
            application = application,
            state = state,
            messageManager = mock(),
            dataManager = mock(),
            notificationManager = mock(),
            nostrBackgroundRuntime = mock<NostrBackgroundRuntime> {
                on { participants } doReturn GeohashParticipantStore()
            },
            liveLocationPrivacyGate = mock(),
            powPreferences = mock(),
            geohashAliases = GeohashAliasRegistry(),
            spamFilter = SpamFilter(),
            geohashConversations = GeohashConversationRegistry(),
            nostrIdentity = mock<NostrIdentityBridge> {
                on { getCachedIdentity(any()) } doReturn NostrIdentity.fromSeed("channel-selection-fixture")
            },
            locationChannelManagerSource = Provider { locationChannels },
            relayManagerSource = Lazy { mock<NostrRelayManager>() },
            locationNotesManagerSource = Provider { mock() },
            identityScope = identityScope,
        )
        session.initialize()
        scheduler.runCurrent()
    }

    @After
    fun tearDown() {
        session.shutdownUiSubscriptions()
        stateScope.cancel()
        identityScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `selecting a location channel steps out of the classic channel and stays joined`() {
        state.setJoinedChannels(setOf("#synthetic"))
        state.setCurrentChannel("#synthetic")

        selected.value = location
        scheduler.runCurrent()

        assertEquals(location, state.selectedLocationChannel.value)
        assertNull(state.currentChannel.value)
        assertEquals(setOf("#synthetic"), state.joinedChannels.value)
    }

    @Test
    fun `going back to mesh leaves the classic channel alone`() {
        // What switching to a classic channel does: the channel is current and mesh is selected.
        selected.value = location
        scheduler.runCurrent()
        state.setCurrentChannel("#synthetic")

        selected.value = ChannelID.Mesh
        scheduler.runCurrent()

        assertEquals("#synthetic", state.currentChannel.value)
        assertEquals(ChannelID.Mesh, state.selectedLocationChannel.value)
    }
}
