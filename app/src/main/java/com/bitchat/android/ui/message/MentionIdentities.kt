package com.bitchat.android.ui.message

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.bitchat.android.chat.splitSuffix
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.model.peerIdentityForMessage

/** Background opacity for a mention chip referring to somebody else. */
internal const val MENTION_CHIP_ALPHA = ChatVisualTokens.HighlightAlpha

/** Opacity applied to the `#abcd` disambiguation suffix so the readable name dominates. */
internal const val SUFFIX_ALPHA = ChatVisualTokens.SenderSuffixAlpha

/** Background opacity for a mention chip referring to you. Slightly stronger to catch the eye. */
internal const val MENTION_CHIP_ALPHA_SELF = ChatVisualTokens.HighlightAlpha

/**
 * Mention token grammar shared by rendered messages and the composer.
 *
 * The optional `#abcd` suffix is part of the mention because it disambiguates peers that use the
 * same nickname. Keeping one regex prevents the composer from styling only `@name` while the
 * rendered transcript styles the complete token.
 */
internal val MENTION_TOKEN_REGEX = Regex("@([\\p{L}0-9_]+(?:#[a-fA-F0-9]{4})?)")

/**
 * Build a case-insensitive mention-token lookup from canonical peer identities.
 *
 * Suffixed names such as `alice#04af` resolve exactly. Their unsuffixed base is only retained when
 * it identifies one peer; ambiguous bases are deliberately omitted rather than coloring a mention
 * as the wrong person.
 */
internal fun buildMentionPeerIdentityMap(
    messages: List<BitchatMessage>,
    knownPeers: List<Pair<String, PeerIdentity>> = emptyList(),
): Map<String, PeerIdentity> = resolveMentionCandidates(
    buildMentionCandidates(messages, knownPeers)
)

internal fun buildMentionCandidates(
    messages: List<BitchatMessage>,
    knownPeers: List<Pair<String, PeerIdentity>> = emptyList(),
): Map<String, Set<PeerIdentity>> {
    val candidates = linkedMapOf<String, MutableSet<PeerIdentity>>()

    fun add(displayName: String, identity: PeerIdentity) {
        val normalizedName = displayName.trim().removePrefix("@")
        if (normalizedName.isEmpty()) return

        val (baseName, suffix) = splitSuffix(normalizedName)
        val exactKey = normalizedName.lowercase(Locale.ROOT)
        candidates.getOrPut(exactKey) { linkedSetOf() }.add(identity)

        if (suffix.isNotEmpty()) {
            val baseKey = baseName.lowercase(Locale.ROOT)
            candidates.getOrPut(baseKey) { linkedSetOf() }.add(identity)
        }
    }

    messages
        .asSequence()
        .filterNot(BitchatMessage::isAppNotice)
        .forEach { add(it.sender, peerIdentityForMessage(it)) }
    knownPeers.forEach { (displayName, identity) -> add(displayName, identity) }

    return candidates
}

internal fun resolveMentionCandidates(
    history: Map<String, Set<PeerIdentity>>,
    participants: Map<String, Set<PeerIdentity>> = emptyMap(),
): Map<String, PeerIdentity> {
    val candidates = history.toMutableMap()
    participants.forEach { (token, identities) ->
        candidates[token] = candidates[token].orEmpty() + identities
    }
    return candidates.mapNotNull { (token, identities) ->
        identities.singleOrNull()?.let { token to it }
    }.toMap()
}

/** History scanning never runs during composition or because presence alone changed. */
@Composable
internal fun rememberMentionPeerIdentities(
    messages: List<BitchatMessage>,
    knownPeers: List<Pair<String, PeerIdentity>> = emptyList(),
    conversationKey: Any? = null,
): Map<String, PeerIdentity> {
    var history by remember(conversationKey) {
        mutableStateOf<Map<String, Set<PeerIdentity>>>(emptyMap())
    }
    LaunchedEffect(conversationKey, messages) {
        history = withContext(Dispatchers.Default) { buildMentionCandidates(messages) }
    }
    val participants = remember(knownPeers) { buildMentionCandidates(emptyList(), knownPeers) }
    return remember(history, participants) { resolveMentionCandidates(history, participants) }
}

internal fun resolveMentionPeerIdentity(
    mention: String,
    mentionPeerIdentities: Map<String, PeerIdentity>,
): PeerIdentity? {
    val mentionWithoutAt = mention.trim().removePrefix("@")
    val baseName = splitSuffix(mentionWithoutAt).first
    return mentionPeerIdentities[mentionWithoutAt.lowercase(Locale.ROOT)]
        ?: mentionPeerIdentities[baseName.lowercase(Locale.ROOT)]
}

/**
 * Resolve the deterministic color for a mention on every surface that displays one.
 *
 * Exact suffixed tokens win; an unsuffixed nickname is only present in the identity map when it is
 * unambiguous. The nickname fallback preserves the legacy behavior for peers with no stable ID.
 */
internal fun colorForMention(
    mention: String,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    palette: PaperPalette,
): Color {
    val mentionWithoutAt = mention.trim().removePrefix("@")
    val identity = resolveMentionPeerIdentity(mentionWithoutAt, mentionPeerIdentities)
        ?: PeerIdentity.nickname(mentionWithoutAt)
    return colorForPeer(identity, palette)
}
