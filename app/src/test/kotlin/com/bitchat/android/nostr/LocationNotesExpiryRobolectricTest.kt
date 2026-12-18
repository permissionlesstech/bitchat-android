package com.bitchat.android.nostr

import android.os.Build
import android.os.Looper
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * iOS location notes can carry a NIP-40 `expiration` tag. A relay may still
 * serve such a note after that time, so Android must not show it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class LocationNotesExpiryRobolectricTest {
    private val geohash = "u4pruydq"
    private val author = NostrIdentity.generate()
    private val handlers = mutableListOf<(NostrEvent) -> Unit>()
    private var now = 1_700_000_000L
    private lateinit var manager: LocationNotesManager
    private lateinit var realClock: () -> Long

    @Before
    fun setUp() {
        LiveLocationPrivacyGate.update(true)
        manager = LocationNotesManager.getInstance()
        realClock = manager.clock
        manager.clock = { now }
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
        manager.clock = realClock
        LiveLocationPrivacyGate.update(false)
    }

    @Test
    fun `expired note is dropped when it arrives`() {
        deliver(signedNote("past", expiration = (now - 60).toString()))
        deliver(signedNote("now", expiration = now.toString()))

        assertTrue(manager.notes.value.isEmpty())
        assertEquals(0, manager.deduplicationIdCount)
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
        val expiresAt = now + 3_600
        val expiring = signedNote("expiring", expiration = expiresAt.toString())
        deliver(expiring)
        deliver(signedNote("plain", expiration = null))
        assertEquals(setOf("expiring", "plain"), shownContents())
        assertEquals(expiresAt, manager.notes.value.single { it.content == "expiring" }.expiresAt)

        now = expiresAt - 1
        manager.pruneExpiredNotes()
        assertEquals(setOf("expiring", "plain"), shownContents())

        now = expiresAt
        manager.pruneExpiredNotes()
        assertEquals(setOf("plain"), shownContents())
        assertEquals(1, manager.deduplicationIdCount)

        // A relay replay of the removed note does not bring it back.
        deliver(expiring)
        assertEquals(setOf("plain"), shownContents())
        assertEquals(1, manager.deduplicationIdCount)
    }

    @Test
    fun `minute timer removes a note that expires while shown`() {
        deliver(signedNote("expiring", expiration = (now + 30).toString()))
        assertEquals(setOf("expiring"), shownContents())

        now += 30
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))

        assertTrue(manager.notes.value.isEmpty())
        assertEquals(0, manager.deduplicationIdCount)
    }

    @Test
    fun `ID set stays bounded while short-lived notes come and go`() {
        repeat(600) { index ->
            deliver(signedNote("note $index", expiration = (now + 1).toString()))
            now += 1
            manager.pruneExpiredNotes()
        }

        assertTrue(manager.notes.value.isEmpty())
        assertEquals(0, manager.deduplicationIdCount)
    }

    private fun deliver(event: NostrEvent) = handlers.first().invoke(event)

    private fun shownContents(): Set<String> = manager.notes.value.map { it.content }.toSet()

    private fun signedNote(content: String, expiration: String?): NostrEvent {
        val tags = mutableListOf(listOf("g", geohash))
        if (expiration != null) {
            tags.add(listOf("expiration", expiration))
        }
        return NostrEvent(
            pubkey = author.publicKeyHex,
            createdAt = now.toInt(),
            kind = NostrKind.TEXT_NOTE,
            tags = tags,
            content = content
        ).sign(author.privateKeyHex)
    }
}
