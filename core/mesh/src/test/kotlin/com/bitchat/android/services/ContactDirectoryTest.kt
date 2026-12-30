package com.bitchat.android.services

import android.content.Context
import android.os.Build
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.model.BitchatMessage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Date
import java.util.UUID
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class ContactDirectoryTest {

    private lateinit var identityManager: SecureIdentityStateManager

    @Before
    fun setup() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences(
            "contact-directory-test-${UUID.randomUUID()}",
            Context.MODE_PRIVATE
        )
        identityManager = SecureIdentityStateManager(prefs, testOnly = true)
        ContactDirectory.initialize(context) { null }
        ContactDirectory.identityManagerProvider = { identityManager }
    }

    @After
    fun tearDown() {
        ContactDirectory.identityManagerProvider = { SecureIdentityStateManager(it) }
    }

    @Test
    fun `an explicit connected peer resolves without scanning the whole mesh`() {
        val peerID = "1111222233334444"
        val mesh = mock<MeshService>()
        whenever(mesh.getPeerInfo(peerID)).thenReturn(PeerInfo(
            id = peerID, nickname = "fixture-name", isConnected = true,
            isDirectConnection = true, noisePublicKey = ByteArray(32) { 1 },
            signingPublicKey = null, isVerifiedNickname = false, lastSeen = 0L,
        ))
        whenever(mesh.getPeerNicknames()).thenReturn(mapOf(peerID to "fixture-name"))
        ContactDirectory.initialize(RuntimeEnvironment.getApplication()) { mesh }

        val resolution = ContactDirectory.resolve(peerID)

        assertEquals(peerID, resolution.meshPeerID)
        assertEquals("fixture-name", resolution.displayName)
        verify(mesh, never()).getPeerNicknames()
    }

    @Test
    fun `a message is ours by the peer ID it carries, not by the name`() {
        val mesh = mock<MeshService>()
        whenever(mesh.myPeerID).thenReturn("1111222233334444")
        ContactDirectory.initialize(RuntimeEnvironment.getApplication()) { mesh }
        fun message(sender: String, peerID: String?) = BitchatMessage(
            sender = sender, content = "hello", timestamp = Date(1L), isPrivate = true,
            senderPeerID = peerID
        )

        fun isOwn(message: BitchatMessage) =
            ContactDirectory.isOwnMessage(RuntimeEnvironment.getApplication(), message)

        assertTrue(isOwn(message("me", "1111222233334444")))
        assertFalse(isOwn(message("me", "5555666677778888")))
        assertFalse(isOwn(message("me", null)))
        assertFalse(isOwn(message("system", "1111222233334444")))
    }

    @Test
    fun `our own messages are known without a running mesh`() {
        val context = RuntimeEnvironment.getApplication()
        val publicKey = ByteArray(32) { 7 }
        val message = BitchatMessage(
            sender = "me", content = "hello", timestamp = Date(1L), isPrivate = true,
            senderPeerID = ContactIdentityResolver.fingerprintHex(publicKey).take(16)
        )
        assertNull(ContactDirectory.ownPeerID(context))
        assertFalse(ContactDirectory.isOwnMessage(context, message))
        assertFalse(ContactDirectory.isOwnMessage(context, message.copy(senderPeerID = "")))

        identityManager.saveStaticKey(ByteArray(32) { 8 }, publicKey)

        assertTrue(ContactDirectory.isOwnMessage(context, message))
        assertFalse(ContactDirectory.isOwnMessage(context, message.copy(senderPeerID = "")))
    }

    @Test
    fun `the cleanup on start spares verified people before anything else is set up`() {
        val context = RuntimeEnvironment.getApplication()
        // As in a new process, where neither the mesh nor the UI has started yet.
        ContactDirectory::class.java.getDeclaredField("appContext")
            .apply { isAccessible = true }
            .set(null, null)
        val fingerprint = "ab".repeat(32)
        identityManager.setVerifiedFingerprint(fingerprint, true)
        val databaseName = "contact-directory-test-${UUID.randomUUID()}.db"
        val database = ConversationDatabase(
            context, databaseName, maxMessagesTotal = 8,
            storageCipher = InMemoryConversationStorageCipher()
        )
        fun receive(conversationID: String, id: String) = database.upsertMessage(
            conversationID, setOf(conversationID), null,
            BitchatMessage(
                id = id, sender = "someone", content = "hello", timestamp = Date(1L),
                isPrivate = true
            ),
            isRead = true
        )

        try {
            repeat(3) { receive("contact_$fingerprint", "verified-$it") }
            repeat(10) { receive("stranger-$it", "spam-$it") }
            database.pruneToRetentionLimits()

            assertEquals(
                listOf("verified-0", "verified-1", "verified-2"),
                database.loadSnapshot().chats["contact_$fingerprint"]?.map { it.id }
            )
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun `verified people are contacts under every ID they are stored by`() {
        val fingerprint = "ab".repeat(32)
        identityManager.setVerifiedFingerprint(fingerprint, true)

        val contacts = ContactDirectory.knownContacts(RuntimeEnvironment.getApplication())

        assertTrue("contact_$fingerprint" in contacts.conversationIDs)
        assertTrue(fingerprint.take(16) in contacts.conversationIDs)
    }

    @Test
    fun `contacts are only complete if every source of them could be read`() {
        val context = RuntimeEnvironment.getApplication()
        FavoritesPersistenceService.initializeForTesting(identityManager)
        try {
            assertTrue(ContactDirectory.knownContacts(context).isComplete)

            ContactDirectory.identityManagerProvider = { error("storage is locked") }
            assertFalse(ContactDirectory.knownContacts(context).isComplete)
        } finally {
            FavoritesPersistenceService.resetForTesting()
        }
        ContactDirectory.identityManagerProvider = { identityManager }
        assertFalse(ContactDirectory.knownContacts(context).isComplete)
    }

    @Test
    fun `offline contact resolves display name from cached fingerprint nickname`() {
        val fingerprint = "ab".repeat(32)
        identityManager.cacheFingerprintNickname(fingerprint, "Alice")

        val resolution = ContactDirectory.resolve("contact_$fingerprint")

        assertEquals("Alice", resolution.displayName)
        assertNull(resolution.meshPeerID)
    }

    @Test
    fun `offline contact without cached nickname has no display name`() {
        val fingerprint = "cd".repeat(32)

        val resolution = ContactDirectory.resolve("contact_$fingerprint")

        assertNull(resolution.displayName)
    }
}
