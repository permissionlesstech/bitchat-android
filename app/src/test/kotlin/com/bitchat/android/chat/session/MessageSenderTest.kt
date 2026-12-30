package com.bitchat.android.chat.session

import android.app.Application
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.CommandProcessor
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.ReplyTarget
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.ui.EnglishStrings
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Who holds the text between pressing Send and the answer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MessageSenderTest {
    private val place = GeohashChannel(GeohashChannelLevel.CITY, "s0000")
    private val composer = "timeline:geo:s0000"
    private val scope = TestScope()
    private val state = ChatState(scope)
    private val messageManager = MessageManager(state)
    private val geohashSession: GeohashSession = mock()
    private val mesh: MeshService = mock()
    private lateinit var sender: MessageSender

    @Before
    fun setUp() {
        AppStateStore.clear()
        whenever(mesh.myPeerID).thenReturn("peer")
        state.setSelectedLocationChannel(ChannelID.Location(place))
        val meshAccess: MeshAccess = mock()
        whenever(meshAccess.unified).thenReturn(mesh)
        sender = MessageSender(
            application = RuntimeEnvironment.getApplication(),
            routerBinder = mock(),
            favoritesProvider = { FavoritesPersistenceService.shared },
            state = state,
            messageManager = messageManager,
            channelManager = mock(),
            privateChatManager = mock(),
            commandProcessor = CommandProcessor(
                state = state,
                messageManager = messageManager,
                channelManager = mock(),
                privateChatManager = mock(),
                strings = EnglishStrings
            ),
            geohashSession = geohashSession,
            groupChatSession = mock(),
            privateChatSession = mock(),
            contactFavorites = mock(),
            mediaSendingManager = mock(),
            conversationListPreferences = mock(),
            meshAccess = meshAccess,
            sessionScope = ChatSessionScope.forTest(scope)
        )
    }

    @After
    fun tearDown() = AppStateStore.clear()

    /** Sends [text] and returns what the location channel reports its result to. */
    private fun sendToPlace(text: String): (Boolean) -> Unit {
        sender.sendComposerMessage(composer, text)
        val result = argumentCaptor<(Boolean) -> Unit>()
        verify(geohashSession).sendGeohashMessage(any(), eq(place), any(), anyOrNull(), result.capture())
        return result.firstValue
    }

    @Test
    fun `an accepted message leaves nothing behind`() {
        val reply = ReplyTarget("m", "fixture-otter", "hi")
        sender.startReply(composer, reply)

        sendToPlace("hello")(true)

        assertEquals("", sender.timelineDrafts[composer].text)
        assertEquals(emptyMap<String, ReplyTarget>(), sender.replyTargets.value)
    }

    @Test
    fun `a command that was not sent returns as it was typed`() {
        sendToPlace("/hug fixture-otter")(false)

        assertEquals("/hug fixture-otter", sender.timelineDrafts[composer].text)
    }

    @Test
    fun `text whose photo was not ready in time stays unsent`() {
        scope.cancel()

        sender.sendComposerMessage(composer, "a caption")

        verifyNoInteractions(geohashSession)
        assertEquals("a caption", sender.timelineDrafts[composer].text)
    }

    @Test
    fun `nothing comes back once everything was erased`() {
        sender.startReply(composer, ReplyTarget("m", "fixture-otter", "hi"))
        val report = sendToPlace("gone for good")

        sender.clearForPanic()
        report(false)

        assertEquals("", sender.timelineDrafts[composer].text)
        assertEquals(emptyMap<String, ReplyTarget>(), sender.replyTargets.value)
        clearInvocations(geohashSession)
        sender.sendComposerMessage(composer, "typed before, ready after")
        verifyNoInteractions(geohashSession)
    }
}
