package com.bitchat.android.nostr

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.DataManager
import com.bitchat.android.ui.ChatState
import com.bitchat.android.ui.MessageManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
@OptIn(ExperimentalCoroutinesApi::class)
class GeohashAliasRegistryCapRobolectricTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AppStateStore.clear()
        GeohashAliasRegistry.resetForTesting()
        app.getSharedPreferences("geohash_alias_registry", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("geohash_conversation_registry", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        GeohashAliasRegistry.resetForTesting()
        AppStateStore.clear()
    }

    @Test
    fun `public kind 20001 presence and kind 20000 chat events do not populate GeohashAliasRegistry`() {
        GeohashAliasRegistry.initialize(app)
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

        assertTrue(GeohashAliasRegistry.snapshot().isEmpty())
        assertTrue(app.getSharedPreferences("geohash_alias_registry", Context.MODE_PRIVATE).all.isEmpty())
    }

    @Test
    fun `put enforces 1024-entry cap in memory and SharedPreferences while keeping updated entries fresh`() {
        GeohashAliasRegistry.initialize(app)
        val keptPubkey = "%016x".format(0) + "0".repeat(48)
        val keptAlias = "nostr_${keptPubkey.take(16)}"
        val evictedAlias = "nostr_${"%016x".format(1)}"

        for (i in 0 until 1024) {
            val pubkey = "%016x".format(i) + "0".repeat(48)
            GeohashAliasRegistry.put("nostr_${pubkey.take(16)}", pubkey)
        }
        // Re-inserting entry 0 moves it to the tail so entry 1 is evicted next.
        GeohashAliasRegistry.put(keptAlias, keptPubkey)

        val newestPubkey = "%016x".format(1024) + "0".repeat(48)
        val newestAlias = "nostr_${newestPubkey.take(16)}"
        GeohashAliasRegistry.put(newestAlias, newestPubkey)

        val prefs = app.getSharedPreferences("geohash_alias_registry", Context.MODE_PRIVATE)
        assertEquals(1024, GeohashAliasRegistry.snapshot().size)
        assertEquals(1024, prefs.all.size)
        assertNull(GeohashAliasRegistry.get(evictedAlias))
        assertNull(prefs.getString(evictedAlias, null))
        assertEquals(keptPubkey, GeohashAliasRegistry.get(keptAlias))
        assertEquals(newestPubkey, GeohashAliasRegistry.get(newestAlias))
    }

    @Test
    fun `initialize trims oversized SharedPreferences to 1024 entries while preserving active DM aliases`() {
        val aliasPrefs = app.getSharedPreferences("geohash_alias_registry", Context.MODE_PRIVATE)
        val convPrefs = app.getSharedPreferences("geohash_conversation_registry", Context.MODE_PRIVATE)
        val editor = aliasPrefs.edit()
        for (i in 0 until 1080) {
            val pubkey = "%016x".format(i) + "0".repeat(48)
            editor.putString("nostr_${pubkey.take(16)}", pubkey)
        }
        editor.commit()

        val activeDmPubkey = "%016x".format(0) + "0".repeat(48)
        val activeDmAlias = "nostr_${activeDmPubkey.take(16)}"
        convPrefs.edit().putString(activeDmAlias, "s0000000").commit()

        GeohashAliasRegistry.initialize(app)

        assertEquals(1024, GeohashAliasRegistry.snapshot().size)
        assertEquals(1024, aliasPrefs.all.size)
        assertEquals(activeDmPubkey, GeohashAliasRegistry.get(activeDmAlias))
        assertEquals(activeDmPubkey, aliasPrefs.getString(activeDmAlias, null))

        // Simulate a subsequent cold restart at exactly 1024 entries followed by new puts:
        // active DM aliases must remain prioritized over stale non-DM aliases.
        GeohashAliasRegistry.resetForTesting()
        GeohashAliasRegistry.initialize(app)
        for (i in 2000 until 2020) {
            val newPubkey = "%016x".format(i) + "0".repeat(48)
            GeohashAliasRegistry.put("nostr_${newPubkey.take(16)}", newPubkey)
        }
        assertEquals(1024, GeohashAliasRegistry.snapshot().size)
        assertEquals(1024, aliasPrefs.all.size)
        assertEquals(activeDmPubkey, GeohashAliasRegistry.get(activeDmAlias))
        assertEquals(activeDmPubkey, aliasPrefs.getString(activeDmAlias, null))
    }

    @Test
    fun `runtime put eviction preserves active DM aliases registered in geohash_conversation_registry`() {
        GeohashAliasRegistry.initialize(app)
        val convPrefs = app.getSharedPreferences("geohash_conversation_registry", Context.MODE_PRIVATE)
        val aliasPrefs = app.getSharedPreferences("geohash_alias_registry", Context.MODE_PRIVATE)

        val activeDmPubkey = "%016x".format(0) + "0".repeat(48)
        val activeDmAlias = "nostr_${activeDmPubkey.take(16)}"
        val firstNonDmAlias = "nostr_${"%016x".format(1)}"

        // Active DM is inserted oldest (index 0) and registered in geohash_conversation_registry.
        GeohashAliasRegistry.put(activeDmAlias, activeDmPubkey)
        convPrefs.edit().putString(activeDmAlias, "s0000000").commit()

        // Fill the remaining slots plus overflow with non-conversation aliases.
        for (i in 1..1024) {
            val pubkey = "%016x".format(i) + "0".repeat(48)
            GeohashAliasRegistry.put("nostr_${pubkey.take(16)}", pubkey)
        }

        assertEquals(1024, GeohashAliasRegistry.snapshot().size)
        assertEquals(1024, aliasPrefs.all.size)
        assertEquals(activeDmPubkey, GeohashAliasRegistry.get(activeDmAlias))
        assertEquals(activeDmPubkey, aliasPrefs.getString(activeDmAlias, null))
        assertNull(GeohashAliasRegistry.get(firstNonDmAlias))
        assertNull(aliasPrefs.getString(firstNonDmAlias, null))

        // When all 1024 resident aliases are active DMs, a new alias must still be retained
        // in both memory and SharedPreferences by evicting the oldest active entry.
        val convEditor = convPrefs.edit()
        GeohashAliasRegistry.snapshot().keys.forEach { convEditor.putString(it, "s0000000") }
        convEditor.commit()
        val incomingPubkey = "%016x".format(9999) + "0".repeat(48)
        val incomingAlias = "nostr_${incomingPubkey.take(16)}"
        GeohashAliasRegistry.put(incomingAlias, incomingPubkey)

        assertEquals(1024, GeohashAliasRegistry.snapshot().size)
        assertEquals(1024, aliasPrefs.all.size)
        assertEquals(incomingPubkey, GeohashAliasRegistry.get(incomingAlias))
        assertEquals(incomingPubkey, aliasPrefs.getString(incomingAlias, null))
        assertNull(GeohashAliasRegistry.get(activeDmAlias))
        assertNull(aliasPrefs.getString(activeDmAlias, null))
    }
}
