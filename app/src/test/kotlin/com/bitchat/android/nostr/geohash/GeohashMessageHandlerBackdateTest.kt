package com.bitchat.android.nostr.geohash

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.services.DataManager
import com.bitchat.android.spam.SpamFilter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Geohash chat keeps the 1-hour trust window, while synced mesh history is judged over 6 hours. */
@RunWith(RobolectricTestRunner::class)
class GeohashMessageHandlerBackdateTest {

    private val application: Application = ApplicationProvider.getApplicationContext()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val testDispatcher = UnconfinedTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val geohash = "zzzzzz"

    private lateinit var chatState: ChatState
    private lateinit var handler: GeohashMessageHandler

    @Before
    fun setup() {
        AppStateStore.clear()
        SpamFilter.shared.reset()
        chatState = ChatState(scope = testScope)
        val dataManager = DataManager(context = application)
        handler = GeohashMessageHandler(
            application = application,
            repo = GeohashRepository(application, chatState, dataManager, testScope),
            scope = testScope,
            dataManager = dataManager,
            addChannelMessage = MessageManager(state = chatState)::addChannelMessage,
            signatureVerificationDispatcher = testDispatcher,
            spamFilterDispatcher = testDispatcher
        )
    }

    @After
    fun tearDown() {
        SpamFilter.shared.reset()
        AppStateStore.clear()
    }

    @Test
    fun `geohash history older than an hour is judged as one burst`() {
        val sender = NostrIdentity.generate()
        val threeHoursAgo = (System.currentTimeMillis() / 1000).toInt() - 3 * 60 * 60
        val lines = listOf(
            "anyone near the north gate right now",
            "the coffee truck by stage two is open again",
            "lost a blue jacket somewhere near the food court",
            "battery at ten percent, heading to the charging tent",
            "rain is starting, bring a poncho if you have one",
            "who is going to the late set tonight",
            "the shuttle back to town leaves every half hour"
        )
        // Seven lines, one minute apart, three hours ago. Clamped to one hour ago they are one
        // burst, so the seventh is over the 6-message budget.
        lines.forEachIndexed { i, line ->
            val event = NostrEvent(
                pubkey = sender.publicKeyHex,
                createdAt = threeHoursAgo + i * 60,
                kind = NostrKind.EPHEMERAL_EVENT,
                tags = listOf(listOf("g", geohash)),
                content = line
            ).sign(sender.privateKeyHex)
            handler.onEvent(event, geohash)
        }

        assertEquals(6, chatState.getChannelMessagesValue()["geo:$geohash"]?.size)
    }
}
