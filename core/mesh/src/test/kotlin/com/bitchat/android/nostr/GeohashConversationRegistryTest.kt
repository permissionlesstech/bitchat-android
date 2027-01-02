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

    @Test
    fun `self-describing geohash IDs resolve without persistence and account-owned legacy aliases stay isolated`() {
        val accountOwned = conversation(1)
        val deletedGeo = conversation(2)
        val rescuedOldAccount = conversation(3)
        stored.edit()
            .putString(accountOwned, "u4pruy")
            .putString(deletedGeo, "zzzzzz")
            .commit()
        legacyAliases.edit()
            .putString(accountOwned, pubkey(1))
            .putString(deletedGeo, pubkey(2))
            .putString(rescuedOldAccount, pubkey(3))
            .commit()

        GeohashConversationRegistry.initialize(app)
        GeohashConversationRegistry.isAccountOwnedLegacyAliasProvider = { it == accountOwned }

        // Self-describing nostr_geo_... resolves directly without writing SharedPreferences.
        val geoID = "nostr_geo_u4pruy_${pubkey(4)}"
        GeohashConversationRegistry.set(geoID, "u4pruy", pubkey(4))
        assertEquals("u4pruy", GeohashConversationRegistry.get(geoID))
        assertEquals(pubkey(4), GeohashConversationRegistry.pubkey(geoID))
        assertTrue(geoID !in stored.all)

        // Ambiguous legacy alias owned by an account DM returns null from get/pubkey/canonicalize.
        assertNull(GeohashConversationRegistry.get(accountOwned))
        assertNull(GeohashConversationRegistry.pubkey(accountOwned))
        assertNull(GeohashConversationRegistry.canonicalLegacyConversationId(accountOwned))

        // retainStored drops both accountOwned and deletedGeo, never rescues accountOwned, and only
        // fires onLegacyGeohashRetired for deletedGeo (not accountOwned or geohash == null).
        val retired = mutableListOf<String>()
        GeohashConversationRegistry.retainStored(
            conversationIDs = listOf(accountOwned, rescuedOldAccount),
            canonicalID = { it },
            onLegacyGeohashRetired = { retired.add(it) }
        )

        assertEquals(listOf(deletedGeo), retired)
        assertTrue(accountOwned !in stored.all)
        assertTrue(deletedGeo !in stored.all)
        assertEquals(pubkey(3), GeohashConversationRegistry.pubkey(rescuedOldAccount))

        // When ownership failed to load, legacy entries stay intact for isolation while migration and retainStored defer.
        val uncertainLegacy = conversation(5)
        GeohashConversationRegistry.set(uncertainLegacy, "u4pruy", pubkey(5))
        restart()
        GeohashConversationRegistry.isAccountOwnershipLoadedProvider = { false }
        assertEquals("u4pruy", GeohashConversationRegistry.get(geoID))
        assertEquals("u4pruy", GeohashConversationRegistry.get(uncertainLegacy))
        assertEquals(pubkey(5), GeohashConversationRegistry.pubkey(uncertainLegacy))
        assertEquals(uncertainLegacy, GeohashConversationRegistry.canonicalLegacyConversationId(uncertainLegacy))
        val retiredWhileUnavailable = mutableListOf<String>()
        GeohashConversationRegistry.retainStored(emptyList(), onLegacyGeohashRetired = retiredWhileUnavailable::add) { it }
        assertTrue(retiredWhileUnavailable.isEmpty())
        GeohashConversationRegistry.isAccountOwnershipLoadedProvider = { true }
        assertEquals("nostr_geo_u4pruy_${pubkey(5)}", GeohashConversationRegistry.canonicalLegacyConversationId(uncertainLegacy))
    }
}
