package com.bitchat.android.services

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlinx.coroutines.runBlocking
import java.util.Date

class AppStateStoreTest {
    @Before
    fun setUp() {
        AppStateStore.resumePrivateConversationsAfterPanic()
        AppStateStore.clear()
    }

    @After
    fun tearDown() {
        AppStateStore.resumePrivateConversationsAfterPanic()
        AppStateStore.clear()
    }

    @Test
    fun `public timeline collapses request sync replay even when android message ids differ`() {
        val timestamp = Date(1_700_000_000_000L)
        val originalDelivery = BitchatMessage(
            id = "random-id-from-first-delivery",
            sender = "alice",
            content = "hello from sync",
            timestamp = timestamp,
            senderPeerID = "1122334455667788"
        )
        val requestSyncReplay = originalDelivery.copy(id = "different-random-id-from-replay")

        AppStateStore.addPublicMessage(originalDelivery)
        AppStateStore.addPublicMessage(requestSyncReplay)

        assertEquals(listOf(originalDelivery), AppStateStore.publicMessages.value)
    }

    @Test
    fun `public timeline still keeps same content sent at different packet timestamps`() {
        val first = BitchatMessage(
            id = "first-packet-id",
            sender = "alice",
            content = "same text",
            timestamp = Date(1_700_000_000_000L),
            senderPeerID = "1122334455667788"
        )
        val second = first.copy(
            id = "second-packet-id",
            timestamp = Date(first.timestamp.time + 1_000L)
        )

        AppStateStore.addPublicMessage(first)
        AppStateStore.addPublicMessage(second)

        assertEquals(listOf(first, second), AppStateStore.publicMessages.value)
    }

    @Test
    fun `status of a sent photo stays with its public or channel message`() {
        val public = BitchatMessage(id = "public", sender = "me", content = "photo", timestamp = Date(1))
        val channel = BitchatMessage(id = "channel", sender = "me", content = "photo", timestamp = Date(2))
        val failed = DeliveryStatus.Failed("not sent")
        AppStateStore.addPublicMessage(public)
        AppStateStore.addChannelMessage("#test", channel)

        AppStateStore.setTimelineMessageStatus("public", failed)
        AppStateStore.setTimelineMessageStatus("channel", failed)

        assertEquals(listOf(public.copy(deliveryStatus = failed)), AppStateStore.publicMessages.value)
        assertEquals(
            listOf(channel.copy(deliveryStatus = failed)),
            AppStateStore.channelMessages.value["#test"]
        )
    }

    @Test
    fun `removed channel message is gone from its channel only`() {
        val removed = BitchatMessage(id = "removed", sender = "me", content = "photo", timestamp = Date(1))
        val kept = BitchatMessage(id = "kept", sender = "me", content = "hello", timestamp = Date(2))
        AppStateStore.addChannelMessage("#test", removed)
        AppStateStore.addChannelMessage("#other", kept)

        AppStateStore.removeChannelMessage("removed")

        assertEquals(emptyList<BitchatMessage>(), AppStateStore.channelMessages.value["#test"])
        assertEquals(listOf(kept), AppStateStore.channelMessages.value["#other"])
    }

    @Test
    fun `peer list merges transport updates instead of overwriting`() {
        AppStateStore.setTransportPeers("WIFI", listOf("wifi-peer"))
        AppStateStore.setTransportPeers("BLE", emptyList())

        assertEquals(listOf("wifi-peer"), AppStateStore.peers.value)

        AppStateStore.setTransportPeers("BLE", listOf("ble-peer"))

        assertEquals(listOf("wifi-peer", "ble-peer"), AppStateStore.peers.value)
    }

    @Test
    fun `direct peers union across transports`() {
        AppStateStore.setTransportDirectPeers("BLE", listOf("ble-1", "shared"))
        AppStateStore.setTransportDirectPeers("WIFI", listOf("wifi-1", "shared"))

        assertEquals(
            setOf("ble-1", "wifi-1", "shared"),
            AppStateStore.getDirectPeers()
        )
        assertEquals(
            setOf("ble-1", "wifi-1", "shared"),
            AppStateStore.directPeers.value
        )
    }

    @Test
    fun `clearing one transport keeps the other transport direct peers`() {
        AppStateStore.setTransportDirectPeers("BLE", listOf("ble-1"))
        AppStateStore.setTransportDirectPeers("WIFI", listOf("wifi-1"))

        AppStateStore.clearTransportDirectPeers("WIFI")

        assertEquals(setOf("ble-1"), AppStateStore.getDirectPeers())
    }

    @Test
    fun `latest direct peer set replaces previous set for same transport`() {
        AppStateStore.setTransportDirectPeers("WIFI", listOf("wifi-1", "wifi-2"))
        AppStateStore.setTransportDirectPeers("WIFI", listOf("wifi-3"))

        assertEquals(setOf("wifi-3"), AppStateStore.getDirectPeers())
    }

    @Test
    fun `private chat aliases merge into canonical peer`() {
        val live = BitchatMessage(id = "live-message", sender = "alice", content = "live", timestamp = Date(1))
        val noise = BitchatMessage(id = "noise-message", sender = "alice", content = "noise", timestamp = Date(2))
        val nostr = BitchatMessage(id = "nostr-message", sender = "alice", content = "nostr", timestamp = Date(3))

        AppStateStore.addPrivateMessage("live-peer", live)
        AppStateStore.addPrivateMessage("noise-hex", noise)
        AppStateStore.addPrivateMessage("nostr_alias", nostr)

        AppStateStore.unifyPrivateChatsIntoPeer("live-peer", listOf("noise-hex", "nostr_alias"))

        assertEquals(setOf("live-peer"), AppStateStore.privateMessages.value.keys)
        assertEquals(listOf(live, noise, nostr), AppStateStore.privateMessages.value["live-peer"])
    }

    @Test
    fun `noise hex private messages are stored under stable contact conversation`() {
        val noiseKeyHex = "00".repeat(32)
        val contactID = ContactIdentityResolver.contactConversationIdForNoiseKey(ByteArray(32))
        val message = BitchatMessage(id = "noise-message", sender = "alice", content = "hello", timestamp = Date(1))

        AppStateStore.addPrivateMessage(noiseKeyHex, message)

        assertEquals(setOf(contactID), AppStateStore.privateMessages.value.keys)
        assertEquals(listOf(message), AppStateStore.privateMessages.value[contactID])
    }

    @Test
    fun `live nickname updates retained conversation metadata`() {
        val message = BitchatMessage(
            id = "rename-message",
            sender = "Alice Old",
            content = "hello",
            timestamp = Date(1),
            isPrivate = true
        )
        AppStateStore.addPrivateMessage("peer-a", message)

        AppStateStore.updatePrivateConversationDisplayNames(
            mapOf("peer-a" to "Alice New")
        )

        assertEquals(
            "Alice New",
            AppStateStore.privateConversationDisplayNames.value.getValue("peer-a")
        )
    }

    @Test
    fun `restored chats and nicknames canonicalize with message aliases`() {
        val noiseKeyHex = "02".repeat(32)
        val contactID = ContactIdentityResolver.contactConversationIdForNoiseKey(
            ByteArray(32) { 2 }
        )
        val message = BitchatMessage(
            id = "restored-alias-message",
            sender = "Alice",
            content = "hello",
            timestamp = Date(1),
            isPrivate = true
        )

        AppStateStore.restorePrivateConversations(
            PersistedConversationSnapshot(
                chats = mapOf(noiseKeyHex to listOf(message)),
                arrivalOrder = listOf(message.id),
                deletedMessageIDs = emptySet(),
                displayNames = mapOf(noiseKeyHex to "Alice Renamed")
            )
        )

        assertEquals(setOf(contactID), AppStateStore.privateMessages.value.keys)
        assertEquals(
            mapOf(contactID to "Alice Renamed"),
            AppStateStore.privateConversationDisplayNames.value
        )
    }

    @Test
    fun `canonicalized private chat history keeps arrival order when peer clocks differ`() {
        val noiseKeyHex = "01".repeat(32)
        val contactID = ContactIdentityResolver.contactConversationIdForNoiseKey(ByteArray(32) { 1 })
        val firstArrival = BitchatMessage(
            id = "first-arrival",
            sender = "alice",
            content = "sent from a clock that is ahead",
            timestamp = Date(3)
        )
        val secondArrival = BitchatMessage(
            id = "second-arrival",
            sender = "alice",
            content = "sent from a clock that is behind",
            timestamp = Date(1)
        )

        AppStateStore.addPrivateMessage(contactID, firstArrival)
        AppStateStore.addPrivateMessage(noiseKeyHex, secondArrival)

        assertEquals(
            listOf(firstArrival, secondArrival),
            AppStateStore.privateMessages.value[contactID]
        )
    }

    @Test
    fun `a message that learns its shared ID keeps its place`() {
        val before = privateMessage("before")
        val live = privateMessage("live-note")
        val after = privateMessage("after")
        listOf(before, live, after).forEach { AppStateStore.addPrivateMessage("peer-a", it) }
        val final = live.copy(id = "media-00112233445566778899aabbccddeeff", content = "final.m4a")

        AppStateStore.replacePrivateMessage("peer-a", live.id, final)

        assertEquals(
            listOf(before, final, after),
            AppStateStore.privateMessages.value.values.single()
        )
        assertTrue(AppStateStore.hasSeenMessage(final.id))
    }

    @Test
    fun `replacing a message that is gone adds the replacement`() {
        val existing = privateMessage("existing")
        AppStateStore.addPrivateMessage("peer-a", existing)
        val replacement = privateMessage("replacement")

        AppStateStore.replacePrivateMessage("peer-a", "missing", replacement)

        assertEquals(listOf(existing, replacement), AppStateStore.privateMessages.value.values.single())
    }

    @Test
    fun `a published location message records the ID others know it by`() {
        val echo = BitchatMessage(id = "temp-1", sender = "me", content = "hi", timestamp = Date(1))
        AppStateStore.addChannelMessage("geo:synthetic", echo)

        AppStateStore.setChannelMessageWireID("geo:synthetic", "temp-1", "event-id")
        AppStateStore.setChannelMessageWireID("geo:synthetic", "unknown", "other-event")

        assertEquals(
            listOf(echo.copy(wireMessageID = "event-id")),
            AppStateStore.channelMessages.value.getValue("geo:synthetic")
        )
    }

    private fun privateMessage(id: String) = BitchatMessage(
        id = id,
        sender = "alice",
        content = "content-$id",
        timestamp = Date(1),
        isPrivate = true
    )

    @Test
    fun `background receipt status persists and cannot be downgraded`() {
        val message = BitchatMessage(
            id = "outgoing-message",
            sender = "bob",
            content = "hello",
            timestamp = Date(1),
            isPrivate = true,
            deliveryStatus = DeliveryStatus.Sending
        )
        AppStateStore.addPrivateMessage("peer-a", message)

        AppStateStore.updatePrivateMessageStatus(
            message.id,
            DeliveryStatus.Delivered("peer-a", Date(2))
        )
        AppStateStore.updatePrivateMessageStatus(
            message.id,
            DeliveryStatus.Read("peer-a", Date(3))
        )
        AppStateStore.updatePrivateMessageStatus(
            message.id,
            DeliveryStatus.Delivered("peer-a", Date(4))
        )

        val status = AppStateStore.privateMessages.value
            .values
            .flatten()
            .single()
            .deliveryStatus
        assertTrue(status is DeliveryStatus.Read)
    }

    @Test
    fun `in flight message can become failed without overwriting confirmed delivery`() {
        val sending = BitchatMessage(
            id = "send-failure",
            sender = "me",
            content = "hello",
            timestamp = Date(1),
            isPrivate = true,
            deliveryStatus = DeliveryStatus.Sending
        )
        AppStateStore.addPrivateMessage("peer-a", sending)

        AppStateStore.updatePrivateMessageStatus(
            sending.id,
            DeliveryStatus.Failed("network unavailable")
        )
        assertTrue(
            AppStateStore.privateMessages.value
                .getValue("peer-a")
                .single()
                .deliveryStatus is DeliveryStatus.Failed
        )

        AppStateStore.updatePrivateMessageStatus(
            sending.id,
            DeliveryStatus.Delivered("alice", Date(2))
        )
        AppStateStore.updatePrivateMessageStatus(
            sending.id,
            DeliveryStatus.Failed("late timeout")
        )
        assertTrue(
            AppStateStore.privateMessages.value
                .getValue("peer-a")
                .single()
                .deliveryStatus is DeliveryStatus.Delivered
        )
    }

    @Test
    fun `closing a conversation releases full payload history but keeps its summary`() {
        repeat(3) { index ->
            AppStateStore.addPrivateMessage(
                "peer-a",
                BitchatMessage(
                    id = "history-$index",
                    sender = "alice",
                    content = "message $index",
                    timestamp = Date(index.toLong()),
                    isPrivate = true
                )
            )
        }

        AppStateStore.releasePrivateConversationHistory("peer-a")

        assertEquals(
            listOf("history-2"),
            AppStateStore.privateMessages.value.getValue("peer-a").map { it.id }
        )
    }

    @Test
    fun `someone who takes our nickname is still somebody else`() {
        AppStateStore.setNickname("me")

        AppStateStore.addPrivateMessage("peer-a", from("peer-a", sender = "me"))

        assertEquals("me", AppStateStore.privateConversationDisplayNames.value["peer-a"])
    }

    @Test
    fun `a message we sent under an earlier name does not name the chat`() {
        // As an older version stored it: nothing says that it is ours.
        AppStateStore.addPrivateMessage("peer-a", from("my-peer-id", sender = "earlier"), forceRead = true)
        AppStateStore.setNickname("me")

        runBlocking {
            AppStateStore.addPrivateMessageDurably(
                "peer-a", from("my-peer-id", sender = "me").copy(author = MessageAuthor.Me), forceRead = false
            )
        }

        assertEquals(null, AppStateStore.privateConversationDisplayNames.value["peer-a"])
    }

    private fun from(senderPeerID: String, sender: String) = BitchatMessage(
        sender = sender,
        content = "synthetic",
        timestamp = Date(1),
        isPrivate = true,
        senderPeerID = senderPeerID
    )

    @Test
    fun `long lived process applies the same bounded private history policy`() {
        AppStateStore.setNickname("me")
        repeat(ConversationDatabase.MAX_MESSAGES_PER_CONVERSATION) { index ->
            AppStateStore.addPrivateMessage(
                "peer-a",
                BitchatMessage(
                    id = "incoming-$index",
                    sender = "alice",
                    content = "message",
                    timestamp = Date(index.toLong()),
                    isPrivate = true
                )
            )
        }
        AppStateStore.addPrivateMessage(
            "peer-a",
            BitchatMessage(
                id = "latest-outgoing",
                sender = "me",
                content = "latest",
                timestamp = Date(Long.MAX_VALUE),
                isPrivate = true
            )
        )

        val retained = AppStateStore.privateMessages.value.getValue("peer-a")
        assertEquals(ConversationDatabase.MAX_MESSAGES_PER_CONVERSATION, retained.size)
        assertEquals("incoming-1", retained.first().id)
        assertEquals("latest-outgoing", retained.last().id)
    }

    @Test
    fun `a flood in one chat keeps half of it for what was read`() {
        val limit = ConversationDatabase.MAX_MESSAGES_PER_CONVERSATION
        @Suppress("UNCHECKED_CAST")
        val unreadFlow = AppStateStore::class.java.getDeclaredField("_unreadPrivateMessageIDs")
            .apply { isAccessible = true }
            .get(AppStateStore) as MutableStateFlow<Map<String, Set<String>>>
        val unread = mutableSetOf<String>()
        fun receive(id: String, isRead: Boolean) {
            if (!isRead) {
                unread += id
                unreadFlow.value = mapOf("peer-a" to unread.toSet())
            }
            AppStateStore.addPrivateMessage(
                "peer-a",
                BitchatMessage(
                    id = id, sender = "alice", content = "message", timestamp = Date(1L),
                    isPrivate = true
                ),
                forceRead = isRead
            )
        }
        repeat(limit) { receive("read-$it", isRead = true) }
        repeat(limit + 5) { receive("unread-$it", isRead = false) }

        val retained = AppStateStore.privateMessages.value.getValue("peer-a").map { it.id }
        assertEquals(
            (limit / 2 until limit).map { "read-$it" } +
                (limit / 2 + 5 until limit + 5).map { "unread-$it" },
            retained
        )
    }

    @Test
    fun `private message admission is atomic`() {
        val message = BitchatMessage(
            id = "same-transport-message",
            sender = "alice",
            content = "hello",
            timestamp = Date(1L),
            isPrivate = true
        )

        assertTrue(AppStateStore.addPrivateMessage("peer-a", message))
        assertFalse(AppStateStore.addPrivateMessage("peer-a", message))

        assertEquals(1, AppStateStore.privateMessages.value.getValue("peer-a").size)
    }

    @Test
    fun `panic clear rejects private messages until explicitly resumed`() {
        val beforePanic = BitchatMessage(
            id = "before-panic",
            sender = "alice",
            content = "erase me",
            timestamp = Date(1L),
            isPrivate = true
        )
        val duringPanic = beforePanic.copy(id = "during-panic")
        val afterPanic = beforePanic.copy(id = "after-panic")

        assertTrue(AppStateStore.addPrivateMessage("peer-a", beforePanic))
        AppStateStore.updatePrivateConversationDisplayNames(
            mapOf("peer-a" to "Alice")
        )
        assertTrue(runBlocking { AppStateStore.panicClearPrivateConversations() })
        assertTrue(AppStateStore.privateMessages.value.isEmpty())
        assertTrue(AppStateStore.privateConversationDisplayNames.value.isEmpty())
        assertFalse(AppStateStore.addPrivateMessage("peer-a", duringPanic))

        AppStateStore.resumePrivateConversationsAfterPanic()

        assertTrue(AppStateStore.addPrivateMessage("peer-a", afterPanic))
        assertEquals(
            listOf(afterPanic),
            AppStateStore.privateMessages.value.getValue("peer-a")
        )
    }

    @Test
    fun `restorePublicMessages merges chronologically and deduplicates by id and content key`() {
        val liveNewer = BitchatMessage(
            id = "live-3",
            sender = "alice",
            content = "latest",
            senderPeerID = "1111222233334444",
            timestamp = Date(3_000L)
        )
        val liveMiddle = BitchatMessage(
            id = "local-uuid-2",
            sender = "me",
            content = "middle",
            senderPeerID = "aaaa1111bbbb2222",
            timestamp = Date(2_000L)
        )
        AppStateStore.addPublicMessage(liveMiddle)
        AppStateStore.addPublicMessage(liveNewer)

        val restoredOldest = BitchatMessage(
            id = "archive-1",
            sender = "bob",
            content = "oldest",
            senderPeerID = "5555666677778888",
            timestamp = Date(1_000L)
        )
        val restoredDuplicateByKey = BitchatMessage(
            id = "packet-hash-2",
            sender = "me",
            content = "middle",
            senderPeerID = "aaaa1111bbbb2222",
            timestamp = Date(2_000L)
        )
        val restoredDuplicateById = liveNewer.copy(content = "different-ignored")

        AppStateStore.restorePublicMessages(
            listOf(restoredDuplicateByKey, restoredOldest, restoredDuplicateById)
        )

        assertEquals(
            listOf("oldest", "middle", "latest"),
            AppStateStore.publicMessages.value.map { it.content }
        )
    }
}
