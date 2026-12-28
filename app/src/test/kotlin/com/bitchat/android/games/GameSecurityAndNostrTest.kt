package com.bitchat.android.games

import com.bitchat.android.games.builtin.BuiltInGames
import com.bitchat.android.games.nostr.GameNostrParser
import com.bitchat.android.games.security.GameTrustEvaluator
import com.bitchat.android.nostr.Bech32
import com.bitchat.android.nostr.NostrCrypto
import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.nostr.NostrKind
import com.bitchat.android.nostr.hexToByteArray
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GameSecurityAndNostrTest {

    private val sampleScript = """
        function init(ctx) { return { count: 0 }; }
        function reduce(s, e, ctx) { return { state: { count: s.count + 1 }, effects: [] }; }
        function render(s, ctx) {
          return {
            header: { title: "Tap Counter", status: String(s.count) },
            blocks: [{ type: "text", body: "Count: " + s.count }],
            actions: [{ id: "inc", label: "+1", style: "primary", action: { type: "inc" } }]
          };
        }
    """.trimIndent()

    private fun signedGameEvent(
        privKeyHex: String,
        pubKeyHex: String,
        content: String = sampleScript,
        slug: String = "tap-counter",
        mpm: Boolean = false
    ): NostrEvent {
        val sha = GameHashUtil.sha256Hex(content)
        return NostrEvent(
            pubkey = pubKeyHex,
            createdAt = 1_766_918_400,
            kind = NostrKind.APP_GAME_SCRIPT,
            tags = listOf(
                listOf("d", slug),
                listOf("name", "Tap Counter"),
                listOf("summary", "Synthetic test script"),
                listOf("version", "1.0.0"),
                listOf("mpm", if (mpm) "true" else "false"),
                listOf("modes", if (mpm) "mpm_1v1" else "solo"),
                listOf("players", if (mpm) "2-2" else "1-1"),
                listOf("caps", if (mpm) "mesh_1v1" else ""),
                listOf("fairness", "deterministic"),
                listOf("runtime", GameManifest.RUNTIME_ID),
                listOf("sha256", sha),
                listOf("t", "bitchat-game")
            ),
            content = content
        ).sign(privKeyHex)
    }

    @Test
    fun `valid signed kind 31995 game script verifies and tampered hash or signature fails closed`() {
        val (priv, pub) = NostrCrypto.generateKeyPair()
        val event = signedGameEvent(priv, pub, mpm = true)
        val parsed = GameNostrParser.parseAndVerifyGameEvent(event).getOrThrow()

        assertEquals("tap-counter", parsed.manifest.slug)
        assertTrue(parsed.manifest.isMpm)
        assertEquals(GameHashUtil.sha256Hex(sampleScript), parsed.manifest.sha256Hex)

        // Tampered content fails both signature and SHA-256 checks
        val tampered = event.copy(content = sampleScript + "\n// tampered")
        assertTrue(GameNostrParser.parseAndVerifyGameEvent(tampered).isFailure)

        // Mismatched mpm flag fails closed
        val badMpmEvent = NostrEvent(
            pubkey = pub,
            createdAt = 1_766_918_400,
            kind = NostrKind.APP_GAME_SCRIPT,
            tags = listOf(
                listOf("d", "bad-mpm"),
                listOf("name", "Bad"),
                listOf("mpm", "true"),
                listOf("modes", "solo"),
                listOf("runtime", GameManifest.RUNTIME_ID),
                listOf("sha256", GameHashUtil.sha256Hex(sampleScript))
            ),
            content = sampleScript
        ).sign(priv)
        assertTrue(GameNostrParser.parseAndVerifyGameEvent(badMpmEvent).isFailure)
    }

    @Test
    fun `four-tier trust evaluator classifies built-in, reputable, unknown, and blocked scripts`() {
        val (_, authorPub) = NostrCrypto.generateKeyPair()
        val (_, curatedPub) = NostrCrypto.generateKeyPair()
        val manifest = BuiltInGames.bySlug("chess")!!.manifest
        val communityManifest = manifest.copy(
            slug = "custom-chess",
            authorPubkeyHex = authorPub,
            sha256Hex = "a".repeat(64)
        )

        // Tier 1: Built-in
        val evaluator = GameTrustEvaluator(
            curatedMaintainerPubkeys = setOf(curatedPub),
            revokedScriptHashes = setOf("b".repeat(64)),
            localContactTrustLookup = { PlaceFeedAuthorTrust.NONE },
            isPubkeyBlockedLookup = { false },
            trustedAuditCountLookup = { 0 }
        )
        assertEquals(ScriptTrustTier.BUILT_IN, evaluator.evaluate(manifest, isBuiltIn = true).tier)

        // Tier 3: Unknown author requires high-friction risk warning
        val unknown = evaluator.evaluate(communityManifest, isBuiltIn = false)
        assertEquals(ScriptTrustTier.UNKNOWN, unknown.tier)
        assertTrue(unknown.requiresHighFrictionWarning)

        // Tier 2: Reputable via curated maintainer key
        val curated = evaluator.evaluate(communityManifest.copy(authorPubkeyHex = curatedPub), isBuiltIn = false)
        assertEquals(ScriptTrustTier.REPUTABLE, curated.tier)
        assertFalse(curated.requiresHighFrictionWarning)

        // Tier 2: Reputable via Verified contact or >=2 WoT audits
        val wotEvaluator = GameTrustEvaluator(
            localContactTrustLookup = { PlaceFeedAuthorTrust.NONE },
            isPubkeyBlockedLookup = { false },
            trustedAuditCountLookup = { 2 }
        )
        assertEquals(ScriptTrustTier.REPUTABLE, wotEvaluator.evaluate(communityManifest).tier)

        // Tier 4: Revoked hash is hard-blocked even if author was curated
        val revoked = evaluator.evaluate(
            communityManifest.copy(authorPubkeyHex = curatedPub, sha256Hex = "b".repeat(64)),
            isBuiltIn = false
        )
        assertEquals(ScriptTrustTier.BLOCKED_OR_REVOKED, revoked.tier)
        assertTrue(revoked.isBlocked)
    }

    @Test
    fun `nip19 naddr decoder parses kind 31995 game addresses`() {
        val (_, pub) = NostrCrypto.generateKeyPair()
        val slug = "mesh-checkers"
        val out = ByteArrayOutputStream()
        val slugBytes = slug.toByteArray(Charsets.UTF_8)
        out.write(0); out.write(slugBytes.size); out.write(slugBytes)
        val pubBytes = pub.hexToByteArray()
        out.write(2); out.write(32); out.write(pubBytes)
        val kindBytes = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(NostrKind.APP_GAME_SCRIPT).array()
        out.write(3); out.write(4); out.write(kindBytes)

        val naddr = Bech32.encode("naddr", out.toByteArray())
        val decoded = GameNostrParser.decodeGameNaddr("nostr:$naddr")
        assertNotNull(decoded)
        assertEquals(NostrKind.APP_GAME_SCRIPT, decoded!!.kind)
        assertEquals(pub, decoded.authorPubkeyHex)
        assertEquals(slug, decoded.slug)
    }
}
