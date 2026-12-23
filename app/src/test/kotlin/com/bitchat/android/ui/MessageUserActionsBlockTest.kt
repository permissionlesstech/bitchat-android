package com.bitchat.android.ui

import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.model.BitchatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class MessageUserActionsBlockTest {

    @Test
    fun bridgedMeshMessageBlocksByAuthenticatedNostrPubkeyNotMeshNickname() {
        val pubkey = "ab".repeat(32)
        val bridged = BitchatMessage(
            id = "evt-bridged-1",
            sender = "alice#abab",
            content = "hello over bridge",
            timestamp = Date(1_700_000_000_000L),
            senderPeerID = "bridge:${pubkey.take(16)}",
            senderNostrPubkey = pubkey,
            isBridged = true
        )

        val bridgedCalls = mutableListOf<Pair<String, String>>()
        val geohashCalls = mutableListOf<Pair<String, String?>>()
        val meshCalls = mutableListOf<Pair<String, String>>()

        MessageUserActions.dispatchBlockAction(
            selectedChannel = ChannelID.Mesh,
            nickname = "alice",
            message = bridged,
            onBlockBridged = { nick, pk -> bridgedCalls += nick to pk },
            onBlockGeohash = { nick, pk -> geohashCalls += nick to pk },
            onBlockMesh = { nick, peerID -> meshCalls += nick to peerID }
        )

        assertEquals(listOf("alice" to pubkey), bridgedCalls)
        assertTrue(geohashCalls.isEmpty())
        assertTrue(meshCalls.isEmpty())
    }

    @Test
    fun bridgedMessageWithoutPubkeyFailsClosedAndNeverBlocksMeshPeer() {
        val bridgedWithoutKey = BitchatMessage(
            id = "evt-bridged-nokey",
            sender = "alice#0000",
            content = "missing key",
            timestamp = Date(1_700_000_000_000L),
            senderPeerID = "bridge:0000000000000000",
            senderNostrPubkey = null,
            isBridged = true
        )

        val bridgedCalls = mutableListOf<Pair<String, String>>()
        val geohashCalls = mutableListOf<Pair<String, String?>>()
        val meshCalls = mutableListOf<Pair<String, String>>()

        MessageUserActions.dispatchBlockAction(
            selectedChannel = ChannelID.Mesh,
            nickname = "alice",
            message = bridgedWithoutKey,
            onBlockBridged = { nick, pk -> bridgedCalls += nick to pk },
            onBlockGeohash = { nick, pk -> geohashCalls += nick to pk },
            onBlockMesh = { nick, peerID -> meshCalls += nick to peerID }
        )

        assertTrue(bridgedCalls.isEmpty())
        assertTrue(geohashCalls.isEmpty())
        assertTrue(meshCalls.isEmpty())
    }

    @Test
    fun regularMeshAndGeohashMessagesKeepExistingBlockRoutes() {
        val meshMsg = BitchatMessage(
            id = "mesh-1",
            sender = "alice",
            content = "local radio",
            timestamp = Date(1_700_000_000_000L),
            senderPeerID = "1122334455667788",
            isBridged = false
        )
        val geoPubkey = "cd".repeat(32)
        val geoMsg = BitchatMessage(
            id = "geo-1",
            sender = "bob#cdcd",
            content = "hello geohash",
            timestamp = Date(1_700_000_000_000L),
            senderNostrPubkey = geoPubkey,
            isBridged = false
        )

        val bridgedCalls = mutableListOf<Pair<String, String>>()
        val geohashCalls = mutableListOf<Pair<String, String?>>()
        val meshCalls = mutableListOf<Pair<String, String>>()

        MessageUserActions.dispatchBlockAction(
            selectedChannel = ChannelID.Mesh,
            nickname = "alice",
            message = meshMsg,
            onBlockBridged = { nick, pk -> bridgedCalls += nick to pk },
            onBlockGeohash = { nick, pk -> geohashCalls += nick to pk },
            onBlockMesh = { nick, peerID -> meshCalls += nick to peerID }
        )
        MessageUserActions.dispatchBlockAction(
            selectedChannel = ChannelID.Location(
                GeohashChannel(GeohashChannelLevel.NEIGHBORHOOD, "u4pruy")
            ),
            nickname = "bob",
            message = geoMsg,
            onBlockBridged = { nick, pk -> bridgedCalls += nick to pk },
            onBlockGeohash = { nick, pk -> geohashCalls += nick to pk },
            onBlockMesh = { nick, peerID -> meshCalls += nick to peerID }
        )

        assertTrue(bridgedCalls.isEmpty())
        assertEquals(listOf("bob" to geoPubkey), geohashCalls)
        assertEquals(listOf("alice" to "1122334455667788"), meshCalls)
    }

    @Test
    fun privateMessageActionIsHiddenAndBlockedForBridgedAuthors() {
        val pubkey = "ef".repeat(32)
        val bridged = BitchatMessage(
            id = "evt-bridged-dm",
            sender = "alice#efef",
            content = "hello over bridge",
            timestamp = Date(1_700_000_000_000L),
            senderPeerID = "bridge:${pubkey.take(16)}",
            senderNostrPubkey = pubkey,
            isBridged = true
        )
        val syntheticBridgePeer = BitchatMessage(
            id = "evt-bridge-prefix-only",
            sender = "alice#efef",
            content = "bridge prefix without flag",
            timestamp = Date(1_700_000_000_000L),
            senderPeerID = "bridge:${pubkey.take(16)}",
            isBridged = false
        )

        assertFalse(MessageUserActions.canSendPrivateMessageFor(bridged))
        assertFalse(MessageUserActions.canSendPrivateMessageFor(syntheticBridgePeer))

        val openedMeshPeers = mutableListOf<String>()
        val geohashShortIds = mutableListOf<String>()
        val geohashNicknames = mutableListOf<String>()

        for (candidate in listOf(bridged, syntheticBridgePeer)) {
            MessageUserActions.dispatchPrivateMessageAction(
                selectedChannel = ChannelID.Mesh,
                nickname = "alice",
                message = candidate,
                resolveMeshPeerId = { "1122334455667788" },
                onStartGeohashDmByShortId = { geohashShortIds += it },
                onStartGeohashDmByNickname = { geohashNicknames += it },
                onShowMeshPrivateChat = { openedMeshPeers += it }
            )
        }
        // Even if a nickname lookup somehow returns a bridge:* ID, never open private chat.
        MessageUserActions.dispatchPrivateMessageAction(
            selectedChannel = ChannelID.Mesh,
            nickname = "alice",
            message = null,
            resolveMeshPeerId = { "bridge:1122334455667788" },
            onStartGeohashDmByShortId = { geohashShortIds += it },
            onStartGeohashDmByNickname = { geohashNicknames += it },
            onShowMeshPrivateChat = { openedMeshPeers += it }
        )

        assertTrue(openedMeshPeers.isEmpty())
        assertTrue(geohashShortIds.isEmpty())
        assertTrue(geohashNicknames.isEmpty())
    }

    @Test
    fun privateMessageActionWorksNormallyForRegularMeshAndGeohashMessages() {
        val meshMsg = BitchatMessage(
            id = "mesh-dm-1",
            sender = "alice",
            content = "local radio",
            timestamp = Date(1_700_000_000_000L),
            senderPeerID = "1122334455667788",
            isBridged = false
        )
        val geoMsg = BitchatMessage(
            id = "geo-dm-1",
            sender = "bob#1234",
            content = "geohash hello",
            timestamp = Date(1_700_000_000_000L),
            senderPeerID = "nostr:deadbeef",
            isBridged = false
        )

        assertTrue(MessageUserActions.canSendPrivateMessageFor(null))
        assertTrue(MessageUserActions.canSendPrivateMessageFor(meshMsg))
        assertTrue(MessageUserActions.canSendPrivateMessageFor(geoMsg))

        val openedMeshPeers = mutableListOf<String>()
        val geohashShortIds = mutableListOf<String>()
        val geohashNicknames = mutableListOf<String>()

        MessageUserActions.dispatchPrivateMessageAction(
            selectedChannel = ChannelID.Mesh,
            nickname = "alice",
            message = meshMsg,
            resolveMeshPeerId = { null },
            onStartGeohashDmByShortId = { geohashShortIds += it },
            onStartGeohashDmByNickname = { geohashNicknames += it },
            onShowMeshPrivateChat = { openedMeshPeers += it }
        )
        MessageUserActions.dispatchPrivateMessageAction(
            selectedChannel = ChannelID.Location(
                GeohashChannel(GeohashChannelLevel.NEIGHBORHOOD, "u4pruy")
            ),
            nickname = "bob",
            message = geoMsg,
            resolveMeshPeerId = { null },
            onStartGeohashDmByShortId = { geohashShortIds += it },
            onStartGeohashDmByNickname = { geohashNicknames += it },
            onShowMeshPrivateChat = { openedMeshPeers += it }
        )

        assertEquals(listOf("1122334455667788"), openedMeshPeers)
        assertEquals(listOf("deadbeef"), geohashShortIds)
        assertTrue(geohashNicknames.isEmpty())
    }

    @Test
    fun privateMessageActionPrefersSenderNostrPubkeyInGeohash() {
        val pubkey = "A".repeat(64)
        val geoMsg = BitchatMessage(
            id = "geo-dm-pubkey",
            sender = "bob#1234",
            content = "geohash hello",
            timestamp = Date(1_700_000_000_000L),
            senderPeerID = "nostr:deadbeef",
            senderNostrPubkey = " $pubkey ",
            isBridged = false
        )

        val directPubkeys = mutableListOf<String>()
        val geohashShortIds = mutableListOf<String>()
        val geohashNicknames = mutableListOf<String>()

        MessageUserActions.dispatchPrivateMessageAction(
            selectedChannel = ChannelID.Location(
                GeohashChannel(GeohashChannelLevel.NEIGHBORHOOD, "u4pruy")
            ),
            nickname = "bob",
            message = geoMsg,
            resolveMeshPeerId = { null },
            onStartGeohashDm = { directPubkeys += it },
            onStartGeohashDmByShortId = { geohashShortIds += it },
            onStartGeohashDmByNickname = { geohashNicknames += it },
            onShowMeshPrivateChat = {}
        )

        assertEquals(listOf("a".repeat(64)), directPubkeys)
        assertTrue(geohashShortIds.isEmpty())
        assertTrue(geohashNicknames.isEmpty())
    }
}
