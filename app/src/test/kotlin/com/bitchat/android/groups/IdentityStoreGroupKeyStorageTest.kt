package com.bitchat.android.groups

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.identity.SecureIdentityStateManager
import java.io.File
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IdentityStoreGroupKeyStorageTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences(
        "group-keys-${UUID.randomUUID()}",
        Context.MODE_PRIVATE
    )
    private val identity = SecureIdentityStateManager(prefs, testOnly = true)

    @Test
    fun `group keys round trip through the identity store under their own prefix`() {
        val storage = IdentityStoreGroupKeyStorage(identity)
        val key = ByteArray(32) { it.toByte() }

        assertTrue(storage.put("groupKey-01", key))
        assertArrayEquals(key, storage.get("groupKey-01"))
        assertTrue(prefs.all.keys.single().startsWith(IdentityStoreGroupKeyStorage.KEY_PREFIX))

        assertTrue(storage.remove("groupKey-01"))
        assertNull(storage.get("groupKey-01"))
    }

    @Test
    fun `group store persists keys in the identity store across restarts`() {
        val metadata = File(temporaryFolder.root, "groups.json")
        val store = GroupStore(IdentityStoreGroupKeyStorage(identity), metadata, testOnly = true)
        val group = store.createGroup("ops", creator())!!
        val key = store.key(group.groupID)!!

        val reloaded = GroupStore(
            IdentityStoreGroupKeyStorage(SecureIdentityStateManager(prefs, testOnly = true)),
            metadata,
            testOnly = true
        )
        assertEquals(group, reloaded.group(group.groupID))
        assertArrayEquals(key, reloaded.key(group.groupID))
    }

    @Test
    fun `group wipe removes only group keys from the identity store`() {
        identity.saveStaticKey(ByteArray(32) { 1 }, ByteArray(32) { 2 })
        identity.storeSecureValueSynchronously("favorite_relationships", "synthetic")
        val store = GroupStore(
            IdentityStoreGroupKeyStorage(identity),
            File(temporaryFolder.root, "groups.json"),
            testOnly = true
        )
        val first = store.createGroup("ops", creator())!!
        val second = store.createGroup("crew", creator())!!

        assertTrue(store.wipe())

        assertNull(store.key(first.groupID))
        assertNull(store.key(second.groupID))
        assertFalse(prefs.all.keys.any { it.startsWith(IdentityStoreGroupKeyStorage.KEY_PREFIX) })
        assertTrue(identity.hasIdentityData())
        assertEquals("synthetic", identity.getSecureValue("favorite_relationships"))
    }

    @Test
    fun `panic identity wipe also removes group keys`() {
        val storage = IdentityStoreGroupKeyStorage(identity)
        assertTrue(storage.put("groupKey-01", ByteArray(32)))

        assertTrue(identity.clearIdentityData())

        assertNull(storage.get("groupKey-01"))
    }

    private fun creator() =
        GroupMember("11".repeat(32), ByteArray(32) { 0x44 }, "creator")
}
