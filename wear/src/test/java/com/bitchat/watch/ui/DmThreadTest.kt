package com.bitchat.watch.ui

import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.TestMeshStores
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The watch opens a DM with the mesh peer ID, and the store files a favourite's messages under
 * that contact's conversation ID. The thread a DM screen reads is the same either way.
 */
@RunWith(RobolectricTestRunner::class)
class DmThreadTest {

    private val stores = TestMeshStores(ApplicationProvider.getApplicationContext())
    private val store = stores.appStateStore
    private val noiseKey = ByteArray(32) { 7 }
    private val peerID = ContactIdentityResolver.peerIdForNoiseKey(noiseKey)

    @Before
    fun favouritesAreLoaded() = stores.favorites.initialize()

    @Test
    fun `a peer who is not a favourite has its thread under the peer ID`() {
        store.addPrivateMessage(peerID, message("m1"))

        assertEquals(listOf("m1"), thread())
    }

    @Test
    fun `a favourite's thread is read with the mesh peer ID the screen was opened with`() {
        favourite()
        store.addPrivateMessage(peerID, message("m1"))
        store.addPrivateMessage(peerID, message("m2"))

        // Filed under the contact, which is why indexing the map with the peer ID finds nothing.
        assertEquals(
            setOf(ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey)),
            store.privateMessages.value.keys,
        )
        assertEquals(listOf("m1", "m2"), thread())
    }

    @Test
    fun `a thread started before the peer became a favourite is still read afterwards`() {
        store.addPrivateMessage(peerID, message("m1"))
        favourite()

        assertEquals(listOf("m1"), thread())

        store.addPrivateMessage(peerID, message("m2"))

        assertEquals(listOf("m1", "m2"), thread())
    }

    @Test
    fun `a peer who favourited us, and whom we did not, is read the same way`() {
        stores.favorites.updatePeerFavoritedUs(noiseKey, theyFavoritedUs = true)
        store.addPrivateMessage(peerID, message("m1"))

        assertEquals(listOf("m1"), thread())
    }

    @Test
    fun `a favourite removed again keeps its thread`() {
        favourite()
        store.addPrivateMessage(peerID, message("m1"))
        stores.favorites.updateFavoriteStatus(noiseKey, nickname = "synthetic-bob", isFavorite = false)
        store.addPrivateMessage(peerID, message("m2"))

        assertEquals(listOf("m1", "m2"), thread())
    }

    private fun thread() = store.privateThread(store.privateMessages.value, peerID).map { it.id }

    private fun favourite() =
        stores.favorites.updateFavoriteStatus(noiseKey, nickname = "synthetic-bob", isFavorite = true)

    private fun message(id: String) = BitchatMessage(
        id = id,
        sender = "synthetic-bob",
        content = "synthetic $id",
        timestamp = Date(0),
        isPrivate = true,
    )
}
