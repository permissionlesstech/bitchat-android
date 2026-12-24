package com.bitchat.android.chat.session

import android.app.Application
import com.bitchat.android.R
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.language.EnglishApplication
import com.bitchat.android.language.EnglishStrings
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.nostr.relay.NostrRelayManager
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.routing.MessageRouterAccess
import dagger.Lazy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Whether a message to a location channel went out, and what is said if it did not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = EnglishApplication::class)
class GeohashSendRobolectricTest {
    private val application: Application = RuntimeEnvironment.getApplication()
    private val place = GeohashChannel(GeohashChannelLevel.CITY, "s0000")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val state = ChatState(scope, AppStateStore)
    private val selected = MutableStateFlow<ChannelID>(ChannelID.Location(place))
    private val locations: LocationChannelManager = mock()
    private val relays: NostrRelayManager = mock()
    private lateinit var identityConstruction: MockedConstruction<SecureIdentityStateManager>
    private lateinit var session: GeohashSession

    @Before
    fun setUp() {
        AppStateStore.clear()
        LiveLocationPrivacyGate.update(true)
        identityConstruction = Mockito.mockConstruction(SecureIdentityStateManager::class.java)
        whenever(locations.selectedChannel).thenReturn(selected)
        whenever(locations.teleported).thenReturn(MutableStateFlow(false))
        whenever(locations.canUseSelectedLocationChannel(place)).thenReturn(true)
        whenever(locations.isSelectedChannelLiveDerived(place)).thenReturn(true)
        whenever(locations.liveLocationTokenForSelectedChannel(place))
            .thenAnswer { LiveLocationPrivacyGate.captureToken() }
        session = GeohashSession(
            application = application,
            state = state,
            messageManager = MessageManager(state, AppStateStore),
            dataManager = DataManager(application),
            notificationManager = mock(),
            channelManager = mock(),
            locationChannelManagerLazy = Lazy { locations },
            nostrRelayManager = relays,
            placeFeedManager = mock(),
            routerAccess = MessageRouterAccess(application),
            sessionScope = ChatSessionScope.forTest(scope)
        )
        session.initialize()
    }

    @After
    fun tearDown() {
        session.shutdownUiSubscriptions()
        scope.cancel()
        identityConstruction.close()
        LiveLocationPrivacyGate.update(false)
        AppStateStore.clear()
    }

    private fun relaysAnswer(answer: () -> Boolean) {
        whenever(
            relays.sendEventToGeohash(
                any(), eq("s0000"), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull(),
                any(), any(), anyOrNull()
            )
        ).thenAnswer { answer() }
    }

    private fun send(): Boolean = runBlocking {
        val result = CompletableDeferred<Boolean>()
        session.sendGeohashMessage("for that place", place, "peer", "synthetic") { result.complete(it) }
        withTimeout(10_000) { result.await() }
    }

    private fun textsIn(geohash: String) =
        AppStateStore.channelMessages.value["geo:$geohash"].orEmpty().map { it.content }

    private fun textsOnMesh() = AppStateStore.publicMessages.value.map { it.content }

    @Test
    fun `a message the relays take is accepted and stays on screen`() {
        relaysAnswer { true }

        assertTrue(send())

        assertEquals(listOf("for that place"), textsIn("s0000"))
    }

    @Test
    fun `our message stays ours after a nickname change and the next owner of the name is not us`() {
        relaysAnswer { true }
        state.setNickname("synthetic")
        assertTrue(send())
        val mine = AppStateStore.channelMessages.value.getValue("geo:s0000").single()
        val theirs = mine.copy(author = MessageAuthor.Other, senderPeerID = "nostr:synthetic-key")

        state.setNickname("renamed")
        assertTrue(mine.isFromSelf("peer"))
        state.setNickname("synthetic")
        assertFalse(theirs.isFromSelf("peer"))
    }

    @Test
    fun `nothing goes out once the live location expired`() {
        LiveLocationPrivacyGate.invalidate()

        assertFalse(send())

        verify(relays, never()).sendEventToGeohash(
            any(), any(), any(), any(), anyOrNull(), any(), anyOrNull(), anyOrNull(), any(), any(), anyOrNull()
        )
        assertEquals(
            listOf(EnglishStrings.get(R.string.geohash_not_sent_location)), textsIn("s0000")
        )
    }

    @Test
    fun `a location lost while the message is made takes it back and says so where the user is now`() {
        relaysAnswer {
            // As when location is switched off: access ends, and so does the place it chose.
            LiveLocationPrivacyGate.invalidate()
            whenever(locations.selectedChannel).thenReturn(MutableStateFlow(ChannelID.Mesh))
            false
        }

        assertFalse(send())

        assertEquals(emptyList<String>(), textsIn("s0000"))
        assertEquals(
            listOf(EnglishStrings.get(R.string.geohash_not_sent_location)), textsOnMesh()
        )
    }

    @Test
    fun `a message the relays refuse for another reason is taken back too`() {
        relaysAnswer { false }

        assertFalse(send())

        assertEquals(listOf(EnglishStrings.get(R.string.media_not_sent)), textsIn("s0000"))
    }

    @Test
    fun `a send after the session has ended is refused`() {
        scope.cancel()

        assertFalse(send())
    }
}
