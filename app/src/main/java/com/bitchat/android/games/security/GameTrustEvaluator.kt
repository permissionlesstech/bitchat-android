package com.bitchat.android.games.security

import android.content.Context
import com.bitchat.android.games.GameManifest
import com.bitchat.android.games.ScriptTrustAssessment
import com.bitchat.android.games.ScriptTrustTier
import com.bitchat.android.games.TrustReason
import com.bitchat.android.games.builtin.BuiltInGames
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedTrustResolver

/**
 * Evaluates a Nostr game script's trust tier according to the 4-tier security model:
 *
 * 1. [ScriptTrustTier.BUILT_IN]: bundled with BitChat & exact built-in SHA-256 hash.
 * 2. [ScriptTrustTier.BLOCKED_OR_REVOKED]: locally blocked author or revoked SHA-256 hash.
 * 3. [ScriptTrustTier.REPUTABLE]: curated maintainer key, locally Verified or Favorite contact,
 *    or >= 2 valid NIP-32 audit attestations from trusted reviewers for this exact SHA-256 hash.
 * 4. [ScriptTrustTier.UNKNOWN]: valid Nostr signature from an unverified author (requires the
 *    mandatory high-friction pre-install security warning).
 */
class GameTrustEvaluator(
    private val curatedMaintainerPubkeys: Set<String> = DEFAULT_CURATED_KEYS,
    private val revokedScriptHashes: Set<String> = emptySet(),
    private val localContactTrustLookup: (String) -> PlaceFeedAuthorTrust,
    private val isPubkeyBlockedLookup: (String) -> Boolean,
    private val trustedAuditCountLookup: (String) -> Int = { 0 }
) {
    fun evaluate(manifest: GameManifest, isBuiltIn: Boolean = false): ScriptTrustAssessment {
        val hash = manifest.sha256Hex.lowercase()
        val pubkey = manifest.authorPubkeyHex.lowercase()

        if (isBuiltIn && pubkey == GameManifest.BUILT_IN_AUTHOR && hash in BuiltInGames.builtInHashes) {
            return ScriptTrustAssessment(
                tier = ScriptTrustTier.BUILT_IN,
                reasons = listOf(TrustReason.BUILT_IN_AUDITED)
            )
        }

        val blockReasons = mutableListOf<TrustReason>()
        if (hash in revokedScriptHashes) blockReasons += TrustReason.REVOKED_HASH
        if (isPubkeyBlockedLookup(pubkey)) blockReasons += TrustReason.BLOCKED_AUTHOR
        if (blockReasons.isNotEmpty()) {
            return ScriptTrustAssessment(
                tier = ScriptTrustTier.BLOCKED_OR_REVOKED,
                reasons = blockReasons
            )
        }

        val reputableReasons = mutableListOf<TrustReason>()
        if (pubkey in curatedMaintainerPubkeys) {
            reputableReasons += TrustReason.CURATED_MAINTAINER
        }
        when (localContactTrustLookup(pubkey)) {
            PlaceFeedAuthorTrust.VERIFIED -> reputableReasons += TrustReason.VERIFIED_CONTACT
            PlaceFeedAuthorTrust.FAVORITE -> reputableReasons += TrustReason.FAVORITE_CONTACT
            PlaceFeedAuthorTrust.NONE -> Unit
        }
        val audits = trustedAuditCountLookup(hash)
        if (audits >= MIN_TRUSTED_AUDITS) {
            reputableReasons += TrustReason.WOT_AUDITED
        }

        if (reputableReasons.isNotEmpty()) {
            return ScriptTrustAssessment(
                tier = ScriptTrustTier.REPUTABLE,
                reasons = reputableReasons,
                auditCount = audits
            )
        }

        return ScriptTrustAssessment(
            tier = ScriptTrustTier.UNKNOWN,
            reasons = listOf(TrustReason.UNKNOWN_AUTHOR),
            auditCount = audits
        )
    }

    companion object {
        const val MIN_TRUSTED_AUDITS = 2
        val DEFAULT_CURATED_KEYS: Set<String> = emptySet()

        fun defaultForContext(
            context: Context,
            isPubkeyBlocked: (String) -> Boolean = { false },
            trustedAuditCount: (String) -> Int = { 0 }
        ): GameTrustEvaluator {
            val appCtx = context.applicationContext ?: context
            return GameTrustEvaluator(
                curatedMaintainerPubkeys = DEFAULT_CURATED_KEYS,
                revokedScriptHashes = emptySet(),
                localContactTrustLookup = { pubkey ->
                    PlaceFeedTrustResolver.trustForPubkey(appCtx, pubkey)
                },
                isPubkeyBlockedLookup = isPubkeyBlocked,
                trustedAuditCountLookup = trustedAuditCount
            )
        }
    }
}
