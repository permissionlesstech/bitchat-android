package com.bitchat.android.nostr.geohash

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.spam.SpamFilter
import com.bitchat.android.services.DataManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GeohashMessageHandlerSpamTest {

    private val application: Application = ApplicationProvider.getApplicationContext()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val testDispatcher = UnconfinedTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val geohash = "zzzzzz"

    private lateinit var chatState: ChatState
    private lateinit var handler: GeohashMessageHandler

    @Before
    fun setup() {
        com.bitchat.android.conversations.AppStateStore.clear()
        SpamFilter.shared.reset()
        chatState = ChatState(scope = testScope, appStateStore = AppStateStore)
        val dataManager = DataManager(context = application)
        handler = GeohashMessageHandler(
            application = application,
            repo = GeohashRepository(application, chatState, dataManager, testScope),
            scope = testScope,
            dataManager = dataManager,
            addChannelMessage = MessageManager(state = chatState, appStateStore = AppStateStore)::addChannelMessage,
            signatureVerificationDispatcher = testDispatcher,
            spamFilterDispatcher = testDispatcher
        )
    }

    @After
    fun tearDown() {
        SpamFilter.shared.reset()
        com.bitchat.android.conversations.AppStateStore.clear()
    }

    private fun event(identity: NostrIdentity, content: String) = NostrEvent(
        pubkey = identity.publicKeyHex,
        createdAt = (System.currentTimeMillis() / 1000).toInt(),
        kind = NostrKind.EPHEMERAL_EVENT,
        tags = listOf(listOf("g", geohash)),
        content = content
    ).sign(identity.privateKeyHex)

    @Test
    fun `flood from one pubkey is cut off after the burst`() {
        val flooder = NostrIdentity.generate()
        (1..8).forEach { handler.onEvent(event(flooder, "hi $it"), geohash) }

        assertEquals(6, chatState.getChannelMessagesValue()["geo:$geohash"]?.size)
    }

    @Test
    fun `same text from many pubkeys is cut off after three copies`() {
        repeat(5) {
            handler.onEvent(event(NostrIdentity.generate(), "Free sats for everyone, claim yours now"), geohash)
        }

        assertEquals(3, chatState.getChannelMessagesValue()["geo:$geohash"]?.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `spoofed cashuB payload is truncated on spamFilterDispatcher before delivery`() {
        val queuedOnSpamDispatcher = ArrayDeque<Runnable>()
        val spamDispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                queuedOnSpamDispatcher.addLast(block)
            }
        }
        val dataManager = DataManager(context = application)
        val localState = ChatState(scope = testScope, appStateStore = AppStateStore)
        val localHandler = GeohashMessageHandler(
            application = application,
            repo = GeohashRepository(application, localState, dataManager, testScope),
            scope = testScope,
            dataManager = dataManager,
            addChannelMessage = MessageManager(state = localState, appStateStore = AppStateStore)::addChannelMessage,
            signatureVerificationDispatcher = testDispatcher,
            spamFilterDispatcher = spamDispatcher
        )

        val previousEnabled = SpamFilter.shared.enabled
        SpamFilter.shared.enabled = false
        try {
            val spoofed = "cashuB" + "A".repeat(12_000)
            localHandler.onEvent(event(NostrIdentity.generate(), spoofed), geohash)

            // Capping and filtering have not run yet because spamFilterDispatcher has not drained.
            assertEquals(1, queuedOnSpamDispatcher.size)
            assertEquals(null, localState.getChannelMessagesValue()["geo:$geohash"])

            while (queuedOnSpamDispatcher.isNotEmpty()) {
                queuedOnSpamDispatcher.removeFirst().run()
            }

            val delivered = localState.getChannelMessagesValue()["geo:$geohash"]?.single()
            assertEquals(GeohashMessageHandler.MAX_GEOHASH_MESSAGE_CHARS + 1, delivered?.content?.length)
            assertEquals("…", delivered?.content?.takeLast(1))
        } finally {
            SpamFilter.shared.enabled = previousEnabled
        }
    }
}
