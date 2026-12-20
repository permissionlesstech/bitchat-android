package com.bitchat.android.ui.walkie

import com.bitchat.android.features.voice.LiveTalker
import com.bitchat.android.features.voice.LiveVoiceScope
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
        assertEquals(WalkieReadiness.LIVE, WalkieTalkieRules.readiness(true, canStreamLive = true))
        assertEquals(WalkieReadiness.VOICE_NOTE, WalkieTalkieRules.readiness(true, canStreamLive = false))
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
}
