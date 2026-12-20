package com.bitchat.android.bridge

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MeshMessageIdentity
import com.bitchat.android.services.AppStateStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class AppStateStoreBridgeReconciliationTest {

    @After
    fun tearDown() {
        AppStateStore.clear()
    }

    @Test
    fun authenticatedRadioMessageReplacesEarlierBridgedAliasInPublicTimeline() {
        val senderPeerId = "aabbccdd11223344"
        val ts = 1_700_000_000_000L
        val content = "hello across islands"
        val stableId = MeshMessageIdentity.stableID(senderPeerId, ts, content)

        val bridged = BitchatMessage(
            id = "nostr-event-id-1",
            sender = "alice#abcd",
            content = content,
            timestamp = Date(ts),
            senderPeerID = "bridge:1122334455667788",
            isBridged = true,
            bridgeRadioMessageIdHint = stableId
        )
        AppStateStore.addPublicMessage(bridged)
        assertEquals(1, AppStateStore.publicMessages.value.size)
        assertTrue(AppStateStore.hasPublicMessageById("nostr-event-id-1"))
        assertFalse(AppStateStore.hasPublicRadioMessage(stableId))

        val radio = BitchatMessage(
            id = "RADIO_PKT_ID_1",
            sender = "alice",
            content = content,
            timestamp = Date(ts),
            senderPeerID = senderPeerId,
            isBridged = false
        )
        AppStateStore.addPublicMessage(radio)

        val timeline = AppStateStore.publicMessages.value
        assertEquals(1, timeline.size)
        assertEquals("RADIO_PKT_ID_1", timeline.first().id)
        assertFalse(timeline.first().isBridged)
        assertFalse(AppStateStore.hasPublicMessageById("nostr-event-id-1"))
        assertTrue(AppStateStore.hasPublicRadioMessage(stableId))
    }

    @Test
    fun boundedRateTrackerEvictsStaleKeysUnderSpoofedKeyChurn() {
        val tracker = BoundedRateTracker(
            maxEventsPerWindow = 5,
            windowMs = 60_000L,
            maxTrackedKeys = 64
        )
        var now = 1_000L
        repeat(500) { i ->
            tracker.allow("spoofed-peer-$i", now)
            now += 10L
        }
        assertTrue(tracker.trackedKeyCount <= 64)
    }

    @Test
    fun bridgedMessagesDeduplicateStrictlyByEventIdEvenWithinSameSecondBucket() {
        val ts = 1_700_000_000_000L
        val first = BitchatMessage(
            id = "nostr-event-id-a",
            sender = "alice#abcd",
            content = "ping",
            timestamp = Date(ts),
            senderPeerID = "bridge:1122334455667788",
            senderNostrPubkey = "1122334455667788".repeat(4),
            isBridged = true
        )
        val secondDistinctEvent = first.copy(id = "nostr-event-id-b")
        val duplicateOfFirst = first.copy()

        AppStateStore.addPublicMessage(first)
        AppStateStore.addPublicMessage(secondDistinctEvent)
        AppStateStore.addPublicMessage(duplicateOfFirst)

        val timeline = AppStateStore.publicMessages.value
        assertEquals(listOf("nostr-event-id-a", "nostr-event-id-b"), timeline.map { it.id })
    }
}
