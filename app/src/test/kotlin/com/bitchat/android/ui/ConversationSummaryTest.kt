package com.bitchat.android.ui

import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.CrewCheckInPayload
import com.bitchat.android.groups.CrewCheckInStatus
import com.bitchat.android.groups.CrewGroupPins
import com.bitchat.android.groups.CrewMemberPin
import com.bitchat.android.groups.CrewTimed
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.services.PrivateMessageArrivalOrder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class ConversationSummaryTest {
    @After
    fun tearDown() {
        PrivateMessageArrivalOrder.clear()
    }

    @Test
    fun `read offline conversation remains present`() {
        val message = incoming("message", "alice", 100L)
        PrivateMessageArrivalOrder.record(message.id)

        val conversations = buildConversationSummaries(
            unreadMessageIDs = emptyMap(),
            privateChats = mapOf("alice-peer" to listOf(message)),
            myPeerID = "my-peer-id",
            canonicalize = { it }
        )

        assertEquals(1, conversations.size)
        assertEquals("alice-peer", conversations.single().conversationID)
        assertEquals(0, conversations.single().unreadCount)
        assertFalse(conversations.single().isConnected)
    }

    @Test
    fun `canonical aliases yield one conversation with unique messages`() {
        val first = incoming("first", "alice", 300L)
        val second = incoming("second", "alice", 100L)
        PrivateMessageArrivalOrder.record(first.id)
        PrivateMessageArrivalOrder.record(second.id)

        val conversations = buildConversationSummaries(
            unreadMessageIDs = mapOf("mesh-alias" to setOf("first"), "nostr_alias" to setOf("second")),
            privateChats = mapOf(
                "mesh-alias" to listOf(first),
                "nostr_alias" to listOf(first, second)
            ),
            myPeerID = "my-peer-id",
            canonicalize = { "contact_alice" }
        )

        assertEquals(1, conversations.size)
        assertEquals(2, conversations.single().unreadCount)
        assertEquals(
            setOf("mesh-alias", "nostr_alias", "contact_alice"),
            conversations.single().identityAliases
        )
        assertEquals("alice", conversations.single().displayName)
        assertEquals(DirectMessageTransport.NOSTR, conversations.single().transport)
    }

    @Test
    fun `conversations sort by latest message whoever is online or unread`() {
        val oldest = summary("oldest", isConnected = true, unreadCount = 2, activity = 100L)
        val newest = summary("newest", isConnected = false, unreadCount = 0, activity = 300L)
        val middle = summary("middle", isConnected = true, unreadCount = 0, activity = 200L)
        val pinned = summary("pinned", isConnected = false, unreadCount = 0, activity = 50L)
            .copy(isPinned = true)

        assertEquals(
            listOf("pinned", "newest", "middle", "oldest"),
            sortConversationSummaries(listOf(oldest, newest, middle, pinned))
                .map { it.conversationID }
        )
    }

    @Test
    fun `groups take their place among people by latest message`() {
        val busy = group(1, "Busy")
        val quiet = group(2, "Quiet")
        val groups = groupSummaries(
            groups = listOf(busy, quiet),
            addedAtMs = mapOf(busy.peerID to 10L, quiet.peerID to 200L),
            privateChats = mapOf(busy.peerID to listOf(incoming("m", "alice", 400L)))
        )
        val people = listOf(
            summary("recent", isConnected = false, unreadCount = 0, activity = 300L),
            summary("old", isConnected = true, unreadCount = 1, activity = 100L)
        )

        // A group nobody has written to counts as active since we joined it.
        assertEquals(
            listOf(busy.peerID, "recent", quiet.peerID, "old"),
            sortConversationSummaries(people + groups).map { it.conversationID }
        )
    }

    @Test
    fun `group preview names its author`() {
        val group = group(1, "Trip")
        val summary = groupSummaries(
            listOf(group),
            privateChats = mapOf(group.peerID to listOf(incoming("m", "alice", 100L)))
        ).single()

        assertEquals("Trip", summary.displayName)
        assertEquals("alice", summary.latestSenderName)
        assertEquals("hello", summary.latestMessagePreview)
        assertFalse(summary.latestMessageIsOutgoing)
        assertTrue(summary.hasMessages)
    }

    @Test
    fun `group notice has no author`() {
        val group = group(1, "Trip")
        val summary = groupSummaries(
            listOf(group),
            privateChats = mapOf(group.peerID to listOf(BitchatMessage.appNotice("notice", isPrivate = true)))
        ).single()

        assertNull(summary.latestSenderName)
    }

    @Test
    fun `own group messages are told apart from a member with our nickname`() {
        val group = group(1, "Trip")
        val memberID = group.members.single().fingerprint.take(16)
        fun isOutgoing(senderPeerID: String) = groupSummaries(
            listOf(group),
            privateChats = mapOf(
                group.peerID to
                    listOf(incoming("m", "me", 100L).copy(senderPeerID = senderPeerID))
            )
        ).single().latestMessageIsOutgoing

        assertTrue(isOutgoing("my-peer-id"))
        assertFalse(isOutgoing(memberID))
        assertFalse("somebody who has left", isOutgoing("a-former-member"))
    }

    @Test
    fun `group without messages is new until opened`() {
        val group = group(1, "Trip")
        val summary = groupSummaries(
            listOf(group),
            newGroupIDs = setOf(group.peerID),
            addedAtMs = mapOf(group.peerID to 70L)
        ).single()

        assertTrue(summary.isNewGroup)
        assertFalse(summary.hasMessages)
        assertEquals(70L, summary.latestMessageAt)
        assertEquals(0, summary.unreadCount)
    }

    @Test
    fun `preview follows local arrival order instead of remote timestamp`() {
        val first = incoming(
            id = "first",
            sender = "alice",
            timestamp = 900L,
            content = "older arrival"
        )
        val second = incoming(
            id = "second",
            sender = "alice",
            timestamp = 100L,
            content = "  latest\nmessage  "
        )
        PrivateMessageArrivalOrder.record(first.id)
        PrivateMessageArrivalOrder.record(second.id)

        val conversation = buildConversationSummaries(
            unreadMessageIDs = emptyMap(),
            privateChats = mapOf("alice-peer" to listOf(first, second)),
            myPeerID = "my-peer-id",
            canonicalize = { it }
        ).single()

        assertEquals("latest message", conversation.latestMessagePreview)
        assertEquals(BitchatMessageType.Message, conversation.latestMessageType)
    }

    @Test
    fun `file preview contains filename without local path`() {
        val message = incoming(
            id = "file",
            sender = "alice",
            timestamp = 100L,
            content = "/private/conversations/quarterly report.pdf",
            type = BitchatMessageType.File
        )

        val conversation = buildConversationSummaries(
            unreadMessageIDs = emptyMap(),
            privateChats = mapOf("alice-peer" to listOf(message)),
            myPeerID = "my-peer-id",
            canonicalize = { it }
        ).single()

        assertEquals("quarterly report.pdf", conversation.latestMessagePreview)
        assertEquals(BitchatMessageType.File, conversation.latestMessageType)
    }

    @Test
    fun `case variants cannot create duplicate conversations or misclassify outgoing messages`() {
        val outgoing = incoming(
            id = "outgoing",
            sender = "Me",
            timestamp = 200L,
            content = "sent by me"
        ).copy(author = MessageAuthor.Me)

        val conversations = buildConversationSummaries(
            unreadMessageIDs = emptyMap(),
            privateChats = mapOf(
                "CONTACT_ALICE" to listOf(outgoing),
                "contact_alice" to listOf(outgoing)
            ),
            myPeerID = "my-peer-id",
            canonicalize = { it }
        )

        assertEquals(1, conversations.size)
        assertEquals(setOf("contact_alice"), conversations.single().identityAliases)
        assertEquals(true, conversations.single().latestMessageIsOutgoing)
    }

    @Test
    fun `outgoing messages remain outgoing after local nickname changes`() {
        val outgoing = incoming(
            id = "outgoing-before-rename",
            sender = "old nickname",
            timestamp = 200L,
            content = "sent before rename"
        ).copy(senderPeerID = "my-stable-peer-id")

        val conversation = buildConversationSummaries(
            unreadMessageIDs = emptyMap(),
            privateChats = mapOf("contact_alice" to listOf(outgoing)),
            myPeerID = "my-stable-peer-id",
            canonicalize = { it }
        ).single()

        assertTrue(conversation.latestMessageIsOutgoing)
        assertEquals(0, conversation.unreadCount)
    }

    @Test
    fun `connected nickname overrides cached conversation names`() {
        assertEquals(
            "Alice Renamed",
            resolveConversationDisplayName(
                fallbackName = "Alice From Message",
                connectedPeerID = "peer-a",
                peerNicknames = mapOf("peer-a" to "Alice Renamed"),
                resolvedContactName = "Alice Favorite Snapshot",
                persistedDisplayName = "Alice Persisted"
            )
        )
    }

    @Test
    fun `geohash nickname replaces the name saved from an older message`() {
        val pubkey = "ab".repeat(32)
        assertEquals(
            "renamed",
            resolveConversationDisplayName(
                fallbackName = "anon6765",
                connectedPeerID = null,
                peerNicknames = emptyMap(),
                resolvedContactName = null,
                persistedDisplayName = "anon6765",
                geohashNicknames = mapOf(pubkey to "renamed"),
                nostrPubkey = pubkey,
                identityAliases = setOf("nostr_${pubkey.take(16)}")
            )
        )
    }

    @Test
    fun `live mesh nickname takes precedence over geohash alias`() {
        val pubkey = "ab".repeat(32)
        assertEquals(
            "Alice Mesh",
            resolveConversationDisplayName(
                fallbackName = "anon6765",
                connectedPeerID = "peer-a",
                peerNicknames = mapOf("peer-a" to "Alice Mesh"),
                resolvedContactName = "Alice Contact",
                persistedDisplayName = "Alice Persisted",
                geohashNicknames = mapOf(pubkey to "Alice Geo"),
                nostrPubkey = pubkey,
                identityAliases = setOf("peer-a", "nostr_${pubkey.take(16)}")
            )
        )
    }

    @Test
    fun `connected display names put live mesh nicknames after geohash aliases`() {
        val pubkey = "ab".repeat(32)
        val geohashAlias = "nostr_geo_u4pruy_$pubkey"

        val names = buildConnectedConversationDisplayNames(
            peerNicknames = mapOf(
                "peer-a" to "Alice Mesh",
                "offline-peer" to "Offline Mesh"
            ),
            connectedPeers = listOf("peer-a"),
            geohashConversationNames = mapOf(pubkey to "Alice Geo"),
            currentGeohash = "u4pruy"
        )

        assertEquals(listOf(geohashAlias, "peer-a"), names.keys.toList())
        assertEquals("Alice Geo", names[geohashAlias])
        assertEquals("Alice Mesh", names["peer-a"])
        assertEquals(null, names["offline-peer"])
        assertEquals(null, names["nostr_${pubkey.take(16)}"])
        assertEquals(
            "Alice Geo",
            resolveConversationDisplayName(
                fallbackName = "anon6765",
                connectedPeerID = null,
                peerNicknames = emptyMap(),
                resolvedContactName = null,
                persistedDisplayName = null,
                geohashNicknames = mapOf(pubkey to "Alice Geo"),
                nostrPubkey = null,
                identityAliases = setOf(geohashAlias)
            )
        )
    }

    @Test
    fun `geohash conversation names distinguish colliding nicknames`() {
        val alice = GeoPerson("ab".repeat(32), "Alice", Date(1))
        val otherAlice = GeoPerson("cd".repeat(32), "alice#9876", Date(1))
        val placeholder = GeoPerson("ef".repeat(32), "anon", Date(1))

        val names = projectGeohashConversationNames(listOf(alice, otherAlice, placeholder))

        assertEquals(mapOf(alice.id to "Alice#abab", otherAlice.id to "alice#cdcd"), names)
        assertEquals(
            "alice#cdcd",
            resolveConversationDisplayName(
                fallbackName = "alice",
                connectedPeerID = null,
                peerNicknames = emptyMap(),
                resolvedContactName = null,
                persistedDisplayName = "alice#9876",
                geohashNicknames = names,
                nostrPubkey = otherAlice.id
            )
        )
    }

    @Test
    fun `presence heartbeats leave the name projection unchanged`() {
        val alice = GeoPerson("ab".repeat(32), "Alice", Date(1))
        val initialNames = projectGeohashConversationNames(listOf(alice))
        val heartbeat = alice.copy(lastSeen = Date(2))

        assertEquals(initialNames, projectGeohashConversationNames(listOf(heartbeat)))
        assertEquals(
            mapOf(alice.id to "Renamed"),
            projectGeohashConversationNames(listOf(heartbeat.copy(displayName = "Renamed")))
        )
    }

    @Test
    fun `anon geohash placeholder does not hide a saved nickname`() {
        val pubkey = "cd".repeat(32)
        assertEquals(
            "kept",
            resolveConversationDisplayName(
                fallbackName = "old",
                connectedPeerID = null,
                peerNicknames = emptyMap(),
                resolvedContactName = null,
                persistedDisplayName = "kept",
                geohashNicknames = mapOf(pubkey to "anon"),
                nostrPubkey = pubkey
            )
        )
    }

    @Test
    fun `persisted nickname is used when no live or contact name remains`() {
        assertEquals(
            "Alice Persisted",
            resolveConversationDisplayName(
                fallbackName = "Alice From Message",
                connectedPeerID = null,
                peerNicknames = emptyMap(),
                resolvedContactName = null,
                persistedDisplayName = "Alice Persisted"
            )
        )
    }

    @Test
    fun `someone who takes our nickname is the other person`() {
        val conversation = buildConversationSummaries(
            unreadMessageIDs = mapOf("contact_alice" to setOf("m")),
            privateChats = mapOf(
                "contact_alice" to listOf(incoming("m", "me", 100L).copy(senderPeerID = "contact_alice"))
            ),
            myPeerID = "my-peer-id",
            canonicalize = { it }
        ).single()

        assertFalse(conversation.latestMessageIsOutgoing)
        assertEquals("me", conversation.displayName)
        assertEquals(1, conversation.unreadCount)
    }

    @Test
    fun `summary-only startup counts messages that are not loaded`() {
        val latest = incoming("latest", "alice", 300L)

        val conversation = buildConversationSummaries(
            unreadMessageIDs = mapOf("contact_alice" to List(47) { "unread-$it" }.toSet()),
            privateChats = mapOf("contact_alice" to listOf(latest)),
            myPeerID = "my-peer-id",
            canonicalize = { it }
        ).single()

        assertEquals(47, conversation.unreadCount)
    }

    @Test
    fun `a reaction previews as its emoji and a withdrawn one previews what came before`() {
        val hello = incoming("m1", "alice", 100L)
        val added = incoming("r1", "alice", 200L, content = "[react:abcd1234:👍]")
        val removed = incoming("r2", "alice", 300L, content = "[react:abcd1234:👍]")

        fun preview(vararg messages: BitchatMessage) = buildConversationSummaries(
            unreadMessageIDs = emptyMap(),
            privateChats = mapOf("alice-peer" to messages.toList()),
            myPeerID = "my-peer-id",
            canonicalize = { it }
        ).single()

        assertEquals("👍", preview(hello, added).latestReaction)
        val withdrawn = preview(hello, added, removed)
        assertEquals(null, withdrawn.latestReaction)
        assertEquals("hello", withdrawn.latestMessagePreview)
    }

    @Test
    fun `a group where someone asks for help comes first until it ends`() {
        val calm = group(1, "calm")
        val alarmed = group(2, "alarmed")
        val pinned = summary("pinned", isConnected = true, unreadCount = 0, activity = 900L)
            .copy(isPinned = true)

        fun order(status: CrewCheckInStatus): List<String> = sortConversationSummaries(
            groupSummaries(
                listOf(calm, alarmed),
                addedAtMs = mapOf(calm.peerID to 200L, alarmed.peerID to 100L),
                crewPins = mapOf(alarmed.peerID to checkIns("ab".repeat(32) to status))
            ) + pinned
        ).map { it.displayName }

        assertEquals(listOf("alarmed", "pinned", "calm"), order(CrewCheckInStatus.SOS))
        assertEquals(listOf("pinned", "calm", "alarmed"), order(CrewCheckInStatus.SAFE))
    }

    @Test
    fun `our own call for help and one of a former member raise no alert`() {
        val mine = "ab".repeat(32)
        val group = group(1, "crew")

        val summary = groupSummaries(
            listOf(group),
            crewPins = mapOf(
                group.peerID to checkIns(
                    mine to CrewCheckInStatus.SOS,
                    "cd".repeat(32) to CrewCheckInStatus.SOS
                )
            ),
            myFingerprint = mine
        ).single()

        assertTrue(summary.crewAlerts.isEmpty())
    }

    private fun checkIns(vararg statuses: Pair<String, CrewCheckInStatus>): CrewGroupPins =
        statuses.associate { (fingerprint, status) ->
            fingerprint to CrewMemberPin(
                fingerprint = fingerprint,
                nickname = "alice",
                location = null,
                checkIn = CrewTimed(CrewCheckInPayload(status), sentAtMs = 1L, expiresAtMs = 2L),
                updatedAtMs = 1L
            )
        }

    private fun group(number: Int, name: String) = BitchatGroup(
        groupID = ByteArray(16) { number.toByte() },
        name = name,
        epoch = 1,
        members = listOf(GroupMember("ab".repeat(32), ByteArray(32), "alice")),
        creatorFingerprint = "ab".repeat(32)
    )

    private fun groupSummaries(
        groups: List<BitchatGroup>,
        newGroupIDs: Set<String> = emptySet(),
        addedAtMs: Map<String, Long> = emptyMap(),
        privateChats: Map<String, List<BitchatMessage>> = emptyMap(),
        crewPins: Map<String, CrewGroupPins> = emptyMap(),
        myFingerprint: String = ""
    ) = buildGroupConversationSummaries(
        groups = groups,
        newGroupIDs = newGroupIDs,
        addedAtMs = addedAtMs,
        unreadMessageIDs = emptyMap(),
        privateChats = privateChats,
        myPeerID = "my-peer-id",
        crewPins = crewPins,
        myFingerprint = myFingerprint
    )

    private fun incoming(
        id: String,
        sender: String,
        timestamp: Long,
        content: String = "hello",
        type: BitchatMessageType = BitchatMessageType.Message
    ) = BitchatMessage(
        id = id,
        sender = sender,
        content = content,
        type = type,
        timestamp = Date(timestamp),
        isPrivate = true
    )

    private fun summary(
        id: String,
        isConnected: Boolean,
        unreadCount: Int,
        activity: Long
    ) = ConversationSummary(
        conversationID = id,
        displayName = id,
        unreadCount = unreadCount,
        latestMessageAt = activity,
        latestActivityOrder = activity,
        latestMessageType = BitchatMessageType.Message,
        latestMessagePreview = "hello",
        transport = DirectMessageTransport.MESH,
        nostrPubkey = null,
        identityAliases = setOf(id),
        isConnected = isConnected
    )
}
