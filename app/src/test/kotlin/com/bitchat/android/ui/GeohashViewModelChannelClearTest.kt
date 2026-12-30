package com.bitchat.android.ui

import com.bitchat.android.ui.message.navigateToGeohash
import android.app.Application
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.chat.ChannelManager
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.chat.session.ChatSessionScope
import com.bitchat.android.chat.session.GeohashSession
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.services.AppStateStore
import com.google.android.gms.common.GoogleApiAvailability
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import com.bitchat.android.services.DataManager

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class GeohashViewModelChannelClearTest {

    private lateinit var application: Application
    private var locationManager: LocationChannelManager? = null
    private lateinit var scope: CoroutineScope
    private lateinit var sessionScope: ChatSessionScope
    private lateinit var state: ChatState
    private lateinit var messageManager: MessageManager
    private lateinit var dataManager: DataManager
    private lateinit var channelManager: ChannelManager
    private var viewModel: GeohashSession? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        AppStateStore.clear()
        application = ApplicationProvider.getApplicationContext()
        val packageInfo = Shadows.shadowOf(application.packageManager)
            .getInternalMutablePackageInfo(application.packageName)
        packageInfo.applicationInfo?.let { info ->
            info.metaData = (info.metaData ?: Bundle()).apply {
                putInt(
                    "com.google.android.gms.version",
                    GoogleApiAvailability.GOOGLE_PLAY_SERVICES_VERSION_CODE
                )
            }
        }
        val manager = LocationChannelManager.getInstance(application)
        locationManager = manager
        manager.select(ChannelID.Mesh)

        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        sessionScope = ChatSessionScope.forTest(scope)
        state = ChatState(scope)
        messageManager = MessageManager(state)
        dataManager = DataManager(application)
        channelManager = ChannelManager(
            state = state,
            messageManager = messageManager,
            dataManager = dataManager,
            coroutineScope = scope,
            onSwitchToMeshLocation = { manager.select(ChannelID.Mesh) },
            strings = EnglishStrings
        )
        viewModel = GeohashSession(
            application = application,
            state = state,
            messageManager = messageManager,
            dataManager = dataManager,
            notificationManager = mock(),
            channelManager = channelManager,
            locationChannelManagerLazy = Lazy { manager },
            nostrRelayManager = NostrRelayManager.getInstance(application),
            placeFeedManager = mock<PlaceFeedManager>(),
            sessionScope = sessionScope
        )
    }

    @After
    fun tearDown() {
        locationManager?.select(ChannelID.Mesh)
        viewModel?.shutdownUiSubscriptions()
        if (::sessionScope.isInitialized) {
            sessionScope.clear()
        }
        if (::scope.isInitialized) {
            scope.cancel()
        }
        AppStateStore.clear()
        com.bitchat.android.nostr.GeohashConversationRegistry.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `initial mesh emission does not clobber active mesh channel`() {
        state.setCurrentChannel("#synthetic-room")

        viewModel!!.initialize()

        assertEquals(ChannelID.Mesh, state.selectedLocationChannel.value)
        assertEquals("#synthetic-room", state.getCurrentChannelValue())
    }

    @Test
    fun `selecting a location channel manually clears active mesh channel`() {
        val syntheticGeo = GeohashChannel(GeohashChannelLevel.CITY, "s0000")
        state.setCurrentChannel("#synthetic-room")
        viewModel!!.initialize()

        locationManager!!.selectManual(syntheticGeo)

        assertEquals(ChannelID.Location(syntheticGeo), state.selectedLocationChannel.value)
        assertNull(state.getCurrentChannelValue())
    }

    @Test
    fun `selecting a location channel via LocationChannelManager select clears active mesh channel`() {
        val syntheticGeo = GeohashChannel(GeohashChannelLevel.CITY, "s0001")
        state.setCurrentChannel("#synthetic-room")
        viewModel!!.initialize()

        locationManager!!.select(ChannelID.Location(syntheticGeo))

        assertEquals(ChannelID.Location(syntheticGeo), state.selectedLocationChannel.value)
        assertNull(state.getCurrentChannelValue())
    }

    @Test
    fun `navigating to a geohash link clears active mesh channel`() {
        state.setCurrentChannel("#synthetic-room")
        viewModel!!.initialize()

        assertTrue(navigateToGeohash(application, "s0000"))

        assertEquals(
            ChannelID.Location(GeohashChannel(GeohashChannelLevel.CITY, "s0000")),
            state.selectedLocationChannel.value
        )
        assertNull(state.getCurrentChannelValue())
    }

    @Test
    fun `switching from a location channel to a mesh channel preserves the joined channel`() {
        val syntheticGeo = GeohashChannel(GeohashChannelLevel.CITY, "s0000")
        val channelManager = ChannelManager(
            state = state,
            messageManager = messageManager,
            dataManager = dataManager,
            coroutineScope = scope,
            onSwitchToMeshLocation = { locationManager!!.select(ChannelID.Mesh) },
            strings = EnglishStrings
        )
        viewModel!!.initialize()

        locationManager!!.selectManual(syntheticGeo)
        assertNull(state.getCurrentChannelValue())

        assertTrue(channelManager.joinChannel("#synthetic-room", myPeerID = "0011223344556677"))

        assertEquals(ChannelID.Mesh, state.selectedLocationChannel.value)
        assertEquals("#synthetic-room", state.getCurrentChannelValue())
    }

    @Test
    fun `startGeohashDM registers normalized alias and geohash conversation`() {
        val syntheticGeo = GeohashChannel(GeohashChannelLevel.CITY, "s0000")
        state.setSelectedLocationChannel(ChannelID.Location(syntheticGeo))
        val pubkeyUpper = "AB".repeat(32)
        val expectedPubkey = pubkeyUpper.lowercase()
        val expectedConvKey = "nostr_${expectedPubkey.take(16)}"
        var openedPeer: String? = null

        viewModel!!.startGeohashDM(pubkeyUpper) { openedPeer = it }

        assertEquals(expectedConvKey, openedPeer)
        assertEquals(expectedPubkey, com.bitchat.android.nostr.GeohashConversationRegistry.pubkey(expectedConvKey))
        assertEquals("s0000", com.bitchat.android.nostr.GeohashConversationRegistry.get(expectedConvKey))
    }
}
