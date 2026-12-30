package com.bitchat.android.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.identity.SecureIdentityStateManager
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
        val legacyAlias = "nostr_1122334455667788"
        val geoID = "nostr_geo_u4pruy_" + "1122334455667788".repeat(4)

        val beforeUpgrade = preferences { it }
        beforeUpgrade.togglePinned(legacyAlias)
        beforeUpgrade.toggleMuted(legacyAlias)
        beforeUpgrade.setDraft(legacyAlias, "geo draft")

        // First load after upgrade maps legacyAlias -> geoID and persists the migrated keys immediately.
        preferences { if (it == legacyAlias) geoID else it }

        // Subsequent load after legacy registry cleanup still restores pin, mute, and draft under geoID.
        val afterCleanup = preferences { it }
        assertEquals(setOf(geoID), afterCleanup.pinned.value)
        assertEquals(setOf(geoID), afterCleanup.muted.value)
        assertEquals(mapOf(geoID to "geo draft"), afterCleanup.drafts.value)
    }

    private fun preferences(
        canonicalize: (String) -> String = ContactDirectory::canonicalConversationId
    ): ConversationListPreferences {
        val sharedPreferences =
            context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
        return ConversationListPreferences(
            stateManager = SecureIdentityStateManager(sharedPreferences, testOnly = true),
            testOnly = true,
            canonicalize = canonicalize
        )
    }
}
