package com.bitchat.android.features.walkie

import com.bitchat.android.features.voice.LiveTalker
import com.bitchat.android.features.voice.LiveVoiceScope
import com.bitchat.android.features.voice.LiveVoiceTransport
import com.bitchat.android.features.voice.PcmLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkieTalkieRulesTest {
    private val direct = WalkieTarget.Direct(
        peerID = "aabbccddeeff0011",
        meshPeerID = "aabbccddeeff0011",
        displayName = "alice"
    )

    @Test
    fun readinessPrefersTheUserSettingOverTheRoute() {
        assertEquals(WalkieReadiness.LIVE_OFF, WalkieTalkieRules.readiness(false, canStreamLive = true))
        assertEquals(
            WalkieReadiness.LIVE_OFF,
            WalkieTalkieRules.readiness(false, canStreamLive = true, canReachInternet = true)
        )
        assertEquals(
            WalkieReadiness.LIVE_OFF,
            WalkieTalkieRules.readiness(false, canStreamLive = false, canReachInternet = true)
        )
        assertEquals(WalkieReadiness.LIVE, WalkieTalkieRules.readiness(true, canStreamLive = true))
        assertEquals(
            WalkieReadiness.LIVE,
            WalkieTalkieRules.readiness(true, canStreamLive = true, canReachInternet = true)
        )
        assertEquals(
            WalkieReadiness.INTERNET,
            WalkieTalkieRules.readiness(true, canStreamLive = false, canReachInternet = true)
        )
        assertEquals(WalkieReadiness.VOICE_NOTE, WalkieTalkieRules.readiness(true, canStreamLive = false))
        assertEquals(
            WalkieReadiness.VOICE_NOTE,
            WalkieTalkieRules.readiness(true, canStreamLive = false, canReachInternet = false)
        )
    }

    @Test
    fun holdStreamsLiveOnlyWhileALiveRecordingIsOnAirOrInItsTail() {
        assertTrue(WalkieTalkieRules.isStreamingLive(WalkieTransmitState.OnAir(startedAtMs = 1L, isLive = true)))
        assertTrue(WalkieTalkieRules.isStreamingLive(WalkieTransmitState.Sending(isLive = true)))

        assertFalse(WalkieTalkieRules.isStreamingLive(WalkieTransmitState.OnAir(startedAtMs = 1L, isLive = false)))
        assertFalse(WalkieTalkieRules.isStreamingLive(WalkieTransmitState.Sending(isLive = false)))
        assertFalse(WalkieTalkieRules.isStreamingLive(WalkieTransmitState.Starting))
        assertFalse(WalkieTalkieRules.isStreamingLive(WalkieTransmitState.Idle))
    }

    @Test
    fun publicMeshListensOnlyToPublicBursts() {
        val talkers = listOf(
            LiveTalker("aabbccddeeff0011", "alice", LiveVoiceScope.DIRECT_MESSAGE),
            LiveTalker("1122334455667788", "bob", LiveVoiceScope.PUBLIC_MESH)
        )
        assertEquals("bob", WalkieTalkieRules.talkerFor(WalkieTarget.PublicMesh, talkers)?.nickname)
    }

    @Test
    fun aDirectChatListensOnlyToThatPersonsPrivateBursts() {
        val talkers = listOf(
            LiveTalker("aabbccddeeff0011", "alice", LiveVoiceScope.PUBLIC_MESH),
            LiveTalker("9999999999999999", "carol", LiveVoiceScope.DIRECT_MESSAGE)
        )
        assertNull(WalkieTalkieRules.talkerFor(direct, talkers))

        val speaking = talkers + LiveTalker("AABBCCDDEEFF0011", "alice", LiveVoiceScope.DIRECT_MESSAGE)
        assertEquals("alice", WalkieTalkieRules.talkerFor(direct, speaking)?.nickname)
    }

    @Test
    fun aGroupListensOnlyToItsOwnBursts() {
        val trip = WalkieTarget.Group("group_0a", "Trip")
        val talkers = listOf(
            LiveTalker("aabbccddeeff0011", "alice", LiveVoiceScope.GROUP, "group_0b"),
            LiveTalker("aabbccddeeff0011", "alice", LiveVoiceScope.DIRECT_MESSAGE)
        )
        assertNull(WalkieTalkieRules.talkerFor(trip, talkers))
        assertNull(WalkieTalkieRules.talkerFor(WalkieTarget.PublicMesh, talkers))
        assertNull(WalkieTalkieRules.talkerFor(direct, talkers.take(1)))

        val speaking = talkers + LiveTalker("99", "bob", LiveVoiceScope.GROUP, "group_0a")
        assertEquals("bob", WalkieTalkieRules.talkerFor(trip, speaking)?.nickname)
        assertEquals(LiveVoiceTransport.MESH, WalkieTalkieRules.talkerFor(trip, speaking)?.transport)

        val internetSpeaking = speaking + LiveTalker(
            peerID = "aa",
            nickname = "carol",
            scope = LiveVoiceScope.GROUP,
            groupConversationID = "group_0a",
            transport = LiveVoiceTransport.INTERNET
        )
        val matched = WalkieTalkieRules.talkerFor(trip, internetSpeaking)
        assertEquals("carol", matched?.nickname)
        assertEquals(LiveVoiceTransport.INTERNET, matched?.transport)
    }

    @Test
    fun groupsSitBetweenMeshAndPeople() {
        val trip = WalkieTarget.Group("group_0a", "trip")
        val band = WalkieTarget.Group("group_0b", "Band")
        fun channels(selected: WalkieTarget, groups: List<WalkieTarget.Group>) =
            WalkieTalkieRules.channels(
                selected, listOf("aabbccddeeff0011"), "mine000000000000",
                mapOf("aabbccddeeff0011" to "alice"), groups
            )

        assertEquals(
            listOf(WalkieTarget.PublicMesh, band, trip, direct),
            channels(WalkieTarget.PublicMesh, listOf(trip, band))
        )
        // Leaving the tuned group must not put another channel under a hold meant for it.
        assertEquals(listOf(WalkieTarget.PublicMesh, trip, direct), channels(trip, emptyList()))
        assertEquals(
            listOf(WalkieTarget.PublicMesh, trip, direct),
            channels(trip.copy(name = "old"), listOf(trip))
        )
    }

    @Test
    fun theNewestTalkerWins() {
        val talkers = listOf(
            LiveTalker("1111111111111111", "first", LiveVoiceScope.PUBLIC_MESH),
            LiveTalker("2222222222222222", "second", LiveVoiceScope.PUBLIC_MESH)
        )
        assertEquals("second", WalkieTalkieRules.talkerFor(WalkieTarget.PublicMesh, talkers)?.nickname)
    }

    @Test
    fun micLevelIsSilentForNoiseAndSaturatesForShouting() {
        assertEquals(0f, WalkieTalkieRules.micLevel(0))
        assertEquals(0f, WalkieTalkieRules.micLevel(150))
        assertEquals(1f, WalkieTalkieRules.micLevel(32_767))
        val speech = WalkieTalkieRules.micLevel(3_000)
        assertTrue(speech in 0.3f..0.9f)
        assertTrue(WalkieTalkieRules.micLevel(6_000) > speech)
    }

    @Test
    fun cancelNeedsADeliberateSlideAwayFromThePad() {
        val radius = 100f
        assertFalse(WalkieTalkieRules.isCancelGesture(0f, radius))
        assertFalse("wobbling at the edge must not cancel", WalkieTalkieRules.isCancelGesture(130f, radius))
        assertTrue(WalkieTalkieRules.isCancelGesture(170f, radius))
    }

    @Test
    fun clockAndProgressFollowTheCap() {
        assertEquals("0:00", WalkieTalkieRules.clockLabel(0))
        assertEquals("0:04", WalkieTalkieRules.clockLabel(4_900))
        assertEquals("1:00", WalkieTalkieRules.clockLabel(WalkieTalkieRules.MAX_TRANSMISSION_MS))
        assertEquals(0.5f, WalkieTalkieRules.progress(WalkieTalkieRules.MAX_TRANSMISSION_MS / 2))
        assertEquals(1f, WalkieTalkieRules.progress(WalkieTalkieRules.MAX_TRANSMISSION_MS * 2))
        assertFalse(WalkieTalkieRules.isNearLimit(30_000))
        assertTrue(WalkieTalkieRules.isNearLimit(WalkieTalkieRules.MAX_TRANSMISSION_MS - 5_000))
    }

    @Test
    fun pcmLevelMeasuresDecodedLoudness() {
        assertEquals(0f, PcmLevel.of(ByteArray(0)))
        assertEquals(0f, PcmLevel.of(ByteArray(64)))
        // A constant 0x2000 (8192) little-endian sample sits just under full display scale.
        val loud = ByteArray(64) { if (it % 2 == 0) 0x00 else 0x20 }
        assertTrue(PcmLevel.of(loud) in 0.85f..1f)
        // Negative samples count as loud as positive ones.
        val negative = ByteArray(64) { if (it % 2 == 0) 0x00 else 0xE0.toByte() }
        assertEquals(PcmLevel.of(loud), PcmLevel.of(negative), 0.001f)
    }

    @Test
    fun cancelOffTheKeyNeedsTheFingerToLeaveItBeyondTheSlop() {
        val w = 300f
        val h = 180f
        assertFalse(WalkieTalkieRules.isCancelGestureOffKey(150f, 90f, w, h, slopPx = 30f))
        assertFalse("grazing the top edge must not cancel", WalkieTalkieRules.isCancelGestureOffKey(150f, -20f, w, h, 30f))
        assertTrue("sliding up into the tape cancels", WalkieTalkieRules.isCancelGestureOffKey(150f, -31f, w, h, 30f))
        assertTrue(WalkieTalkieRules.isCancelGestureOffKey(-40f, 90f, w, h, 30f))
        assertTrue(WalkieTalkieRules.isCancelGestureOffKey(340f, 90f, w, h, 30f))
    }

    @Test
    fun channelsPutMeshFirstThenPeopleAlphabetically() {
        val channels = WalkieTalkieRules.channels(
            selected = WalkieTarget.PublicMesh,
            connectedPeerIDs = listOf("cccc000000000003", "mine000000000000", "aaaa000000000001", "bbbb000000000002"),
            myPeerID = "mine000000000000",
            nicknames = mapOf("aaaa000000000001" to "zed", "bbbb000000000002" to "Amy")
        )
        assertEquals(WalkieTarget.PublicMesh, channels.first())
        // Unnamed peers fall back to their ID prefix; my own ID never becomes a channel.
        assertEquals(listOf("Amy", "cccc0000", "zed"), channels.drop(1).map { (it as WalkieTarget.Direct).displayName })
    }

    @Test
    fun theSelectedDirectChannelStaysAfterItsPeerLeaves() {
        val opened = WalkieTarget.Direct(peerID = "noisekey", meshPeerID = "dddd000000000004", displayName = "dee")
        val channels = WalkieTalkieRules.channels(opened, emptyList(), "mine000000000000", emptyMap())
        assertEquals(listOf(WalkieTarget.PublicMesh, opened), channels)
    }

    @Test
    fun theSelectedDirectChannelKeepsItsConversationIdButTakesAFresherName() {
        val opened = WalkieTarget.Direct(peerID = "noisekey", meshPeerID = "dddd000000000004", displayName = "old")
        val channels = WalkieTalkieRules.channels(
            opened,
            listOf("DDDD000000000004"),
            "mine000000000000",
            mapOf("DDDD000000000004" to "new")
        )
        assertEquals(2, channels.size)
        val direct = channels[1] as WalkieTarget.Direct
        assertEquals("noisekey", direct.peerID)
        assertEquals("new", direct.displayName)
        assertEquals(opened.channelKey, direct.channelKey)
    }

    @Test
    fun channelKeysIgnoreCaseAndSeparateMeshFromPeople() {
        assertEquals("#mesh", WalkieTarget.PublicMesh.channelKey)
        assertEquals(
            WalkieTarget.Direct("a", "ABCD", "x").channelKey,
            WalkieTarget.Direct("b", "abcd", "y").channelKey
        )
    }

    @Test
    fun theTunerSnapsToTheNearestStationWithinTheBand() {
        assertEquals(0, WalkieTalkieRules.nearestStation(-500f, 100f, 5))
        assertEquals(1, WalkieTalkieRules.nearestStation(149f, 100f, 5))
        assertEquals(2, WalkieTalkieRules.nearestStation(151f, 100f, 5))
        assertEquals(4, WalkieTalkieRules.nearestStation(9_000f, 100f, 5))
        assertEquals(0, WalkieTalkieRules.nearestStation(50f, 100f, 0))
    }
}
