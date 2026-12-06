package com.bitchat.android.nostr

import android.os.Build
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * iOS location notes can carry a NIP-40 `expiration` tag. A relay may still
 * serve such a note after that time, so Android must not show it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class LocationNotesExpiryRobolectricTest {
    private val geohash = "u4pruydq"
    private val handlers = mutableListOf<(NostrEvent) -> Unit>()
    private lateinit var manager: LocationNotesManager

    @Before
    fun setUp() {
        LiveLocationPrivacyGate.update(true)
        manager = LocationNotesManager.getInstance()
        manager.initialize(
            relayManager = { error("not used") },
            subscribe = { _, subscriptionId, handler ->
                handlers.add(handler)
                subscriptionId
            },
            unsubscribe = {},
            sendEvent = { _, _, _ -> },
            deriveIdentity = { error("not used") }
        )
        manager.setGeohash(geohash)
        assertFalse("setGeohash must subscribe", handlers.isEmpty())
    }

    @After
    fun tearDown() {
        manager.stop()
        LiveLocationPrivacyGate.update(false)
    }

    @Test
    fun `expired note is dropped when it arrives`() {
        val now = nowSeconds()
        deliver(signedNote("past", expiration = (now - 60).toString()))
        deliver(signedNote("now", expiration = now.toString()))

        assertTrue(manager.notes.value.isEmpty())
    }

    @Test
    fun `note without a readable expiration is shown`() {
        deliver(signedNote("plain", expiration = null))
        deliver(signedNote("unreadable", expiration = "soon"))

        assertEquals(setOf("plain", "unreadable"), shownContents())
        assertTrue(manager.notes.value.all { it.expiresAt == null })
    }

    @Test
    fun `shown note is removed once its expiration has come`() {
        val expiresAt = nowSeconds() + 3_600
        deliver(signedNote("expiring", expiration = expiresAt.toString()))
        deliver(signedNote("plain", expiration = null))

        assertEquals(setOf("expiring", "plain"), shownContents())
        assertEquals(expiresAt, manager.notes.value.single { it.content == "expiring" }.expiresAt)

        manager.pruneExpiredNotes(nowSeconds = expiresAt - 1)
        assertEquals(setOf("expiring", "plain"), shownContents())

        manager.pruneExpiredNotes(nowSeconds = expiresAt)
        assertEquals(setOf("plain"), shownContents())
    }

    private fun deliver(event: NostrEvent) = handlers.first().invoke(event)

    private fun shownContents(): Set<String> = manager.notes.value.map { it.content }.toSet()

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000

    private fun signedNote(content: String, expiration: String?): NostrEvent {
        val author = NostrIdentity.generate()
        val tags = mutableListOf(listOf("g", geohash))
        if (expiration != null) {
            tags.add(listOf("expiration", expiration))
        }
        return NostrEvent(
            pubkey = author.publicKeyHex,
            createdAt = nowSeconds().toInt(),
            kind = NostrKind.TEXT_NOTE,
            tags = tags,
            content = content
        ).sign(author.privateKeyHex)
    }
}
