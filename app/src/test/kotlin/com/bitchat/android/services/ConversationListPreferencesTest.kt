package com.bitchat.android.services

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.nostr.GeohashConversationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class ConversationListPreferencesTest {
    private lateinit var context: Context
    private lateinit var preferencesName: String

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        preferencesName = "conversation-list-${UUID.randomUUID()}"
        ContactDirectory.initialize(context) { null }
    }

    @After
    fun tearDown() {
        ContactDirectory.initialize(context) { null }
    }

    @Test
    fun `pin mute and draft persist while conversation removal clears all three`() {
        val first = preferences()
        first.togglePinned("CONTACT_ALICE")
        first.toggleMuted("contact_alice")
        first.setDraft("contact_alice", "unfinished reply")

        val restored = preferences()
        assertTrue(restored.isPinned("contact_alice"))
        assertTrue(restored.isMuted("CONTACT_ALICE"))
        assertTrue(restored.draftFor("contact_alice") == "unfinished reply")

        restored.removeConversation("contact_alice")
        val afterDelete = preferences()
        assertFalse(afterDelete.isPinned("contact_alice"))
        assertFalse(afterDelete.isMuted("contact_alice"))
        assertNull(afterDelete.draftFor("contact_alice"))
    }

    @Test
    fun `text that could not be sent returns above the draft and is kept whole`() {
        val long = "x".repeat(20_000)
        val preferences = preferences()
        preferences.setDraft("contact_alice", "typed since")

        preferences.returnToDraft("CONTACT_ALICE", "refused")
        preferences.returnToDraft("contact_bob", long)
        preferences.returnToDraft("contact_carol", " ")

        val restored = preferences()
        assertEquals("refused\ntyped since", restored.draftFor("contact_alice"))
        assertEquals(long, restored.draftFor("contact_bob"))
        assertNull(restored.draftFor("contact_carol"))
    }

    @Test
    fun `text added to a draft goes below it, once`() {
        val preferences = preferences()
        preferences.addToDraft("contact_alice", "on my way")
        assertEquals("on my way", preferences.draftFor("contact_alice"))

        preferences.setDraft("contact_alice", "half a thought ")
        preferences.addToDraft("contact_alice", "on my way")
        preferences.addToDraft("contact_alice", "on my way")
        assertEquals("half a thought\non my way", preferences().draftFor("contact_alice"))
    }

    @Test
    fun `draft persistence is globally bounded and panic clear is durable`() {
        val preferences = preferences()
        repeat(60) { index ->
            preferences.setDraft("peer-$index", "x".repeat(3_000))
        }

        assertTrue(preferences.drafts.value.size <= 50)
        assertTrue(preferences.drafts.value.values.sumOf(String::length) <= 128_000)
        assertNull(preferences.draftFor("peer-0"))
        assertTrue(preferences.draftFor("peer-59")?.isNotEmpty() == true)

        preferences.togglePinned("peer-59")
        preferences.toggleMuted("peer-59")
        preferences.clearAll()

        val afterPanic = preferences()
        assertTrue(afterPanic.pinned.value.isEmpty())
        assertTrue(afterPanic.muted.value.isEmpty())
        assertTrue(afterPanic.drafts.value.isEmpty())
    }

    @Test
    fun `identity canonicalization preserves pin mute and draft state`() {
        val peerID = "1122334455667788"
        val contactID = "contact_alice"
        val beforeIdentityResolution = preferences(canonicalize = { it })
        beforeIdentityResolution.togglePinned(peerID)
        beforeIdentityResolution.toggleMuted(peerID)
        beforeIdentityResolution.setDraft(peerID, "unfinished reply")

        val afterIdentityResolution = preferences(
            canonicalize = { value ->
                if (value.equals(peerID, ignoreCase = true)) contactID else value
            }
        )
        afterIdentityResolution.canonicalizeAliases()

        assertEquals(setOf(contactID), afterIdentityResolution.pinned.value)
        assertEquals(setOf(contactID), afterIdentityResolution.muted.value)
        assertEquals(
            mapOf(contactID to "unfinished reply"),
            afterIdentityResolution.drafts.value
        )
    }

    @Test
    fun `migrated legacy geohash preferences persist immediately on load`() {
        val pinAlias = "nostr_1122334455667788"
        val pinGeoID = "nostr_geo_u4pruy_" + "1122334455667788".repeat(4)
        val muteAlias = "nostr_2233445566778899"
        val muteGeoID = "nostr_geo_u4pruy_" + "2233445566778899".repeat(4)
        val draftAlias = "nostr_33445566778899aa"
        val draftGeoID = "nostr_geo_u4pruy_" + "33445566778899aa".repeat(4)
        val blankDraftAlias = "nostr_445566778899aabb"
        val blankDraftGeoID = "nostr_geo_u4pruy_" + "445566778899aabb".repeat(4)
        val accountAlias = "nostr_5566778899aabbcc"

        val beforeUpgrade = preferences { it }
        beforeUpgrade.togglePinned(pinAlias)
        beforeUpgrade.toggleMuted(muteAlias)
        beforeUpgrade.setDraft(draftAlias, "geo draft")
        beforeUpgrade.togglePinned(accountAlias)
        // Seed a blank legacy draft entry directly to verify blank drafts are not retained.
        val shared = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
        val seededDrafts = org.json.JSONObject(shared.getString("conversation_drafts_v1", "{}") ?: "{}")
        seededDrafts.put(blankDraftAlias, "   ")
        shared.edit().putString("conversation_drafts_v1", seededDrafts.toString()).commit()

        val mapping = mapOf(
            pinAlias to pinGeoID,
            muteAlias to muteGeoID,
            draftAlias to draftGeoID,
            blankDraftAlias to blankDraftGeoID
        )
        // First load after upgrade maps unambiguous legacy geohash aliases and persists them immediately.
        val upgraded = preferences { mapping[it] ?: it }
        assertEquals(setOf(pinAlias, muteAlias, draftAlias), upgraded.startupLegacyGeohashAliases)

        val persistedOnLoad = preferences { it }
        assertEquals(emptySet<String>(), persistedOnLoad.startupLegacyGeohashAliases)
        assertEquals(setOf(pinGeoID, accountAlias), persistedOnLoad.pinned.value)
        assertEquals(setOf(muteGeoID), persistedOnLoad.muted.value)
        assertEquals(mapOf(draftGeoID to "geo draft"), persistedOnLoad.drafts.value)

        // UI initializing first and mutating preferences preserves the initial startup snapshot and persists edits.
        upgraded.togglePinned(pinGeoID)
        upgraded.removeConversation(draftGeoID)
        upgraded.setDraft(muteGeoID, "edited after load")
        assertEquals(setOf(pinAlias, muteAlias, draftAlias), upgraded.startupLegacyGeohashAliases)

        val afterEdits = preferences { it }
        assertEquals(setOf(accountAlias), afterEdits.pinned.value)
        assertEquals(setOf(muteGeoID), afterEdits.muted.value)
        assertEquals(mapOf(muteGeoID to "edited after load"), afterEdits.drafts.value)
    }

    @Test
    fun `preference read or migration write failure reports null startup aliases without blocking later writes`() {
        val backing = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
        val legacyAlias = "nostr_1122334455667788"
        val geoID = "nostr_geo_u4pruy_" + "1122334455667788".repeat(4)
        backing.edit()
            .putString("conversation_muted_v1", org.json.JSONArray(listOf(legacyAlias, "contact_bob")).toString())
            .putString("conversation_drafts_v1", org.json.JSONObject(mapOf(legacyAlias to "saved draft")).toString())
            .commit()

        var failReadKey: String? = "conversation_drafts_v1"
        var failWriteKey: String? = null
        val flakyPrefs = object : SharedPreferences by backing {
            override fun getString(key: String?, defValue: String?): String? {
                if (key == failReadKey) throw SecurityException("decrypt failed")
                return backing.getString(key, defValue)
            }

            override fun edit(): SharedPreferences.Editor {
                val delegate = backing.edit()
                return object : SharedPreferences.Editor by delegate {
                    override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                        if (key == failWriteKey) throw SecurityException("encrypt failed")
                        delegate.putString(key, value)
                        return this
                    }
                }
            }
        }

        // Read failure reports null startup aliases while keeping UI writes self-healing.
        val afterReadFailure = preferences(sharedPreferences = flakyPrefs) {
            if (it == legacyAlias) geoID else it
        }
        assertNull(afterReadFailure.startupLegacyGeohashAliases)
        afterReadFailure.setDraft("contact_alice", "typed draft")
        afterReadFailure.returnToDraft("contact_alice", "failed send")
        assertEquals("failed send\ntyped draft", afterReadFailure.draftFor("contact_alice"))

        // Migration write failure reports null startup aliases while preserving readable migrated entries in memory.
        backing.edit()
            .putString("conversation_muted_v1", org.json.JSONArray(listOf(legacyAlias, "contact_bob")).toString())
            .commit()
        failReadKey = null
        failWriteKey = "conversation_muted_v1"
        val afterWriteFailure = preferences(sharedPreferences = flakyPrefs) {
            if (it == legacyAlias) geoID else it
        }
        assertNull(afterWriteFailure.startupLegacyGeohashAliases)
        assertEquals(setOf(geoID, "contact_bob"), afterWriteFailure.muted.value)

        // Corrupt JSON falls back cleanly to empty non-null startup aliases so retainStored is not blocked forever.
        failWriteKey = null
        backing.edit()
            .putString("conversation_pinned_v1", "not-json")
            .putString("conversation_muted_v1", "[]")
            .putString("conversation_drafts_v1", "{bad")
            .commit()
        val afterCorruptJson = preferences { it }
        assertEquals(emptySet<String>(), afterCorruptJson.startupLegacyGeohashAliases)
        assertTrue(afterCorruptJson.pinned.value.isEmpty())
        assertTrue(afterCorruptJson.drafts.value.isEmpty())

        // While ownership loading failed, an unmigrated muted legacy alias still mutes incoming matching nostr_geo_ DMs.
        val deferredPubkey = "1122334455667788".repeat(4)
        val deferredGeoID = "nostr_geo_u4pruy_$deferredPubkey"
        val differentGeoID = "nostr_geo_zzzzzz_$deferredPubkey"
        try {
            GeohashConversationRegistry.set(legacyAlias, "u4pruy", deferredPubkey)
            GeohashConversationRegistry.isAccountOwnershipLoadedProvider = { false }
            backing.edit()
                .putString("conversation_muted_v1", org.json.JSONArray(listOf(legacyAlias)).toString())
                .commit()
            val deferredPrefs = preferences()
            assertNull(deferredPrefs.startupLegacyGeohashAliases)
            assertFalse(deferredPrefs.isMuted(deferredGeoID))
            assertTrue(deferredPrefs.isMuted(deferredGeoID, includeDeferredLegacyGeohash = true))
            assertFalse(deferredPrefs.isMuted(differentGeoID, includeDeferredLegacyGeohash = true))
            assertEquals(setOf(legacyAlias), deferredPrefs.muted.value)
            // Mid-process recovery keeps notification mute active until canonicalizeAliases runs, unless account-owned.
            GeohashConversationRegistry.isAccountOwnershipLoadedProvider = { true }
            assertTrue(deferredPrefs.isMuted(deferredGeoID, includeDeferredLegacyGeohash = true))
            GeohashConversationRegistry.isAccountOwnedLegacyAliasProvider = { it == legacyAlias }
            assertFalse(deferredPrefs.isMuted(deferredGeoID, includeDeferredLegacyGeohash = true))
        } finally {
            GeohashConversationRegistry.isAccountOwnedLegacyAliasProvider = { false }
            GeohashConversationRegistry.isAccountOwnershipLoadedProvider = { true }
            GeohashConversationRegistry.clear()
        }
    }

    private fun preferences(
        sharedPreferences: SharedPreferences =
            context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE),
        canonicalize: (String) -> String = ContactDirectory::canonicalConversationId
    ): ConversationListPreferences = ConversationListPreferences(
        stateManager = SecureIdentityStateManager(sharedPreferences, testOnly = true),
        testOnly = true,
        canonicalize = canonicalize
    )
}
