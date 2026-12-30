package com.bitchat.android.nostr

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], application = Application::class)
class GeohashConversationRegistryTest {

    private lateinit var app: Application
    private lateinit var stored: SharedPreferences
    private lateinit var legacyAliases: SharedPreferences

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        stored = app.getSharedPreferences("geohash_conversation_registry", Context.MODE_PRIVATE)
        legacyAliases = app.getSharedPreferences("geohash_alias_registry", Context.MODE_PRIVATE)
        stored.edit().clear().commit()
        legacyAliases.edit().clear().commit()
        GeohashConversationRegistry.resetForTesting()
    }

    @After
    fun tearDown() {
        GeohashConversationRegistry.resetForTesting()
    }

    private fun pubkey(index: Int) = "%016x".format(index) + "0".repeat(48)
    private fun conversation(index: Int) = "nostr_${pubkey(index).take(16)}"

    private fun restart() {
        GeohashConversationRegistry.resetForTesting()
        GeohashConversationRegistry.initialize(app)
    }

    private fun retain(vararg conversationIDs: String) =
        GeohashConversationRegistry.retainStored(conversationIDs.toList()) { it }

    @Test
    fun `geohash and key survive a restart together`() {
        GeohashConversationRegistry.initialize(app)
        GeohashConversationRegistry.set(conversation(1), "zzzzzz", pubkey(1).uppercase())

        restart()

        assertEquals("zzzzzz", GeohashConversationRegistry.get(conversation(1)))
        assertEquals(pubkey(1), GeohashConversationRegistry.pubkey(conversation(1)))
    }

    @Test
    fun `the oldest conversation keeps its key however many newer ones there are`() {
        GeohashConversationRegistry.initialize(app)
        val all = (0..1_500).map(::conversation)
        all.forEachIndexed { index, id ->
            GeohashConversationRegistry.set(id, "zzzzzz", pubkey(index))
        }

        restart()
        retain(*all.toTypedArray())

        assertEquals(pubkey(0), GeohashConversationRegistry.pubkey(conversation(0)))
        assertEquals("zzzzzz", GeohashConversationRegistry.get(conversation(0)))
    }

    @Test
    fun `opening a known conversation without a channel keeps its geohash`() {
        GeohashConversationRegistry.set(conversation(1), "zzzzzz", pubkey(1))
        GeohashConversationRegistry.set(conversation(1), null, pubkey(1))

        assertEquals("zzzzzz", GeohashConversationRegistry.get(conversation(1)))
    }

    @Test
    fun `upgrading keeps the people we have conversations with and drops everyone else`() {
        stored.edit().putString(conversation(1), "zzzzzz").commit()
        legacyAliases.edit().apply {
            for (index in 0 until 2_000) putString(conversation(index), pubkey(index))
        }.commit()

        GeohashConversationRegistry.initialize(app)
        assertEquals(pubkey(1), GeohashConversationRegistry.pubkey(conversation(1)))
        // Conversation 2 has messages, but was never tied to a geohash.
        retain(conversation(1), conversation(2))

        assertTrue(legacyAliases.all.isEmpty())
        restart()
        assertEquals("zzzzzz", GeohashConversationRegistry.get(conversation(1)))
        assertEquals(pubkey(1), GeohashConversationRegistry.pubkey(conversation(1)))
        assertNull(GeohashConversationRegistry.get(conversation(2)))
        assertEquals(pubkey(2), GeohashConversationRegistry.pubkey(conversation(2)))
        assertEquals(setOf(pubkey(1), pubkey(2)), GeohashConversationRegistry.pubkeys())
    }

    @Test
    fun `an upgraded conversation whose key is unknown is still a location-channel DM`() {
        stored.edit().putString(conversation(1), "zzzzzz").commit()

        GeohashConversationRegistry.initialize(app)
        restart()

        assertEquals("zzzzzz", GeohashConversationRegistry.get(conversation(1)))
        assertNull(GeohashConversationRegistry.pubkey(conversation(1)))
    }

    @Test
    fun `records go with their conversation, except those of this session`() {
        GeohashConversationRegistry.initialize(app)
        for (index in 1..3) {
            GeohashConversationRegistry.set(conversation(index), "zzzzzz", pubkey(index))
        }
        restart()
        GeohashConversationRegistry.set(conversation(4), "zzzzzz", pubkey(4))

        // Conversation 2 is stored under the ID of a contact by now.
        GeohashConversationRegistry.retainStored(listOf(conversation(1), "contact_two")) {
            if (it == conversation(2)) "contact_two" else it
        }

        val kept = setOf(pubkey(1), pubkey(2), pubkey(4))
        assertEquals(kept, GeohashConversationRegistry.pubkeys())
        restart()
        assertEquals(kept, GeohashConversationRegistry.pubkeys())
    }

    @Test
    fun `clearing also removes what older versions stored`() {
        stored.edit().putString(conversation(1), "zzzzzz").commit()
        legacyAliases.edit().putString(conversation(1), pubkey(1)).commit()
        GeohashConversationRegistry.initialize(app)

        GeohashConversationRegistry.clear()

        assertNull(GeohashConversationRegistry.get(conversation(1)))
        assertNull(GeohashConversationRegistry.pubkey(conversation(1)))
        assertTrue(stored.all.isEmpty())
        assertTrue(legacyAliases.all.isEmpty())
    }
}
