package com.bitchat.android.nostr

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.DataManager
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class GeohashPublicEventRegistryTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AppStateStore.clear()
        GeohashConversationRegistry.initialize(app)
        GeohashConversationRegistry.clear()
    }

    @After
    fun tearDown() {
        GeohashConversationRegistry.clear()
        AppStateStore.clear()
    }

    @Test
    fun `public kind 20001 presence and kind 20000 chat events leave no conversation record`() {
        val dispatcher = UnconfinedTestDispatcher()
        val scope = TestScope(dispatcher)
        val state = ChatState(scope = scope)
        val dataManager = DataManager(app)
        val handler = GeohashMessageHandler(
            application = app,
            repo = GeohashRepository(app, state, dataManager, scope),
            scope = scope,
            dataManager = dataManager,
            addChannelMessage = MessageManager(state)::addChannelMessage,
            signatureVerificationDispatcher = dispatcher,
            spamFilterDispatcher = dispatcher
        )
        // Synthetic channel and keys; no live location or relay connections.
        val geohash = "zzzzzz"

        val presenceIdentity = NostrIdentity.generate()
        val presenceEvent = NostrEvent(
            pubkey = presenceIdentity.publicKeyHex,
            createdAt = (System.currentTimeMillis() / 1000).toInt(),
            kind = NostrKind.GEOHASH_PRESENCE,
            tags = listOf(listOf("g", geohash)),
            content = ""
        ).sign(presenceIdentity.privateKeyHex)

        val chatIdentity = NostrIdentity.generate()
        val chatEvent = NostrEvent(
            pubkey = chatIdentity.publicKeyHex,
            createdAt = (System.currentTimeMillis() / 1000).toInt(),
            kind = NostrKind.EPHEMERAL_EVENT,
            tags = listOf(listOf("g", geohash)),
            content = "hello channel"
        ).sign(chatIdentity.privateKeyHex)

        handler.onEvent(presenceEvent, geohash)
        handler.onEvent(chatEvent, geohash)

        assertTrue(GeohashConversationRegistry.pubkeys().isEmpty())
        assertTrue(app.getSharedPreferences("geohash_conversation_registry", Context.MODE_PRIVATE).all.isEmpty())
    }
}
