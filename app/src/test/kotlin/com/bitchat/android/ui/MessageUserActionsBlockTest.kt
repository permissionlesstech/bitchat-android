package com.bitchat.android.ui

import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.model.BitchatMessage
import org.junit.Assert.assertEquals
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
        val meshCalls = mutableListOf<String>()

        MessageUserActions.dispatchBlockAction(
            selectedChannel = ChannelID.Mesh,
            nickname = "alice",
            message = bridged,
            onBlockBridged = { nick, pk -> bridgedCalls += nick to pk },
            onBlockGeohash = { nick, pk -> geohashCalls += nick to pk },
            onBlockMesh = { nick -> meshCalls += nick }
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
        val meshCalls = mutableListOf<String>()

        MessageUserActions.dispatchBlockAction(
            selectedChannel = ChannelID.Mesh,
            nickname = "alice",
            message = bridgedWithoutKey,
            onBlockBridged = { nick, pk -> bridgedCalls += nick to pk },
            onBlockGeohash = { nick, pk -> geohashCalls += nick to pk },
            onBlockMesh = { nick -> meshCalls += nick }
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
        val meshCalls = mutableListOf<String>()

        MessageUserActions.dispatchBlockAction(
            selectedChannel = ChannelID.Mesh,
            nickname = "alice",
            message = meshMsg,
            onBlockBridged = { nick, pk -> bridgedCalls += nick to pk },
            onBlockGeohash = { nick, pk -> geohashCalls += nick to pk },
            onBlockMesh = { nick -> meshCalls += nick }
        )
        MessageUserActions.dispatchBlockAction(
            selectedChannel = ChannelID.Location(
                GeohashChannel(GeohashChannelLevel.NEIGHBORHOOD, "u4pruy")
            ),
            nickname = "bob",
            message = geoMsg,
            onBlockBridged = { nick, pk -> bridgedCalls += nick to pk },
            onBlockGeohash = { nick, pk -> geohashCalls += nick to pk },
            onBlockMesh = { nick -> meshCalls += nick }
        )

        assertTrue(bridgedCalls.isEmpty())
        assertEquals(listOf("bob" to geoPubkey), geohashCalls)
        assertEquals(listOf("alice"), meshCalls)
    }
}
