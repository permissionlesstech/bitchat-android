package com.bitchat.android.chat

import java.text.Normalizer
import java.util.*

/**
 * Split a name into base and a '#abcd' suffix if present (matches iOS splitSuffix exactly)
 */
fun splitSuffix(name: String): Pair<String, String> {
    if (name.length < 5) return Pair(name, "")
    
    val suffix = name.takeLast(5)
    if (suffix.startsWith("#") && suffix.drop(1).all { 
        it.isDigit() || it.lowercaseChar() in 'a'..'f' 
    }) {
        val base = name.dropLast(5)
        return Pair(base, suffix)
    }
    
    return Pair(name, "")
}

/**
 * Resolve a typed nickname to a mesh peer ID.
 *
 * An unsuffixed name is accepted only when it identifies exactly one peer.
 * Colliding nicknames must be disambiguated with the `#xxxx` people-list suffix
 * (first four hex characters of the peer ID), matching mention coloring.
 */
internal sealed class NicknameResolution {
    data class Unique(val peerID: String) : NicknameResolution()
    data object None : NicknameResolution()
    data object Ambiguous : NicknameResolution()
}

private fun canonicalNickname(name: String): String = Normalizer.normalize(
    Normalizer.normalize(name.trim(), Normalizer.Form.NFC).lowercase(Locale.ROOT),
    Normalizer.Form.NFC
)

internal fun resolvePeerIDForNickname(
    query: String,
    nicknames: Map<String, String>,
    suffixOf: (String) -> String = { "#${it.take(4)}" },
): NicknameResolution {
    val target = query.trim().removePrefix("@")
    if (target.isEmpty()) return NicknameResolution.None

    val (base, suffix) = splitSuffix(target)
    val matches = linkedSetOf<String>()
    for ((peerID, nickname) in nicknames) {
        // A claimed suffix is display text, never proof of the peer's identity.
        val nick = splitSuffix(nickname.trim()).first
        if (suffix.isEmpty() && canonicalNickname(nick) == canonicalNickname(base)) {
            matches.add(peerID)
            continue
        }
        if (suffix.isNotEmpty() && canonicalNickname(nick) == canonicalNickname(base)) {
            if (suffixOf(peerID).equals(suffix, ignoreCase = true)) {
                matches.add(peerID)
            }
        }
    }
    return when (matches.size) {
        0 -> NicknameResolution.None
        1 -> NicknameResolution.Unique(matches.first())
        else -> NicknameResolution.Ambiguous
    }
}

internal fun uniquePeerIDForNickname(
    query: String,
    nicknames: Map<String, String>,
    suffixOf: (String) -> String = { "#${it.take(4)}" },
): String? = (resolvePeerIDForNickname(query, nicknames, suffixOf) as? NicknameResolution.Unique)?.peerID

/** First four hex characters of a mesh peer ID, matching mention coloring. */
internal fun meshPeerSuffix(peerID: String): String = "#${peerID.take(4)}"

internal fun canonicalNicknameBase(name: String): String = canonicalNickname(splitSuffix(name.trim()).first)

internal fun duplicateMeshBaseNames(nicknames: Map<String, String>): Set<String> =
    nicknames.values
        .groupingBy { canonicalNicknameBase(it) }
        .eachCount()
        .filterValues { it > 1 }
        .keys

/**
 * People-list / autocomplete suffix for a mesh peer.
 *
 * Mesh nicknames are stored unsuffixed, unlike some geohash announcements, so a collision
 * has to derive `#xxxx` from the peer ID, never from self-claimed nickname text.
 */
internal fun meshIdentitySuffix(
    peerID: String,
    displayName: String,
    showHashSuffix: Boolean,
): String {
    if (!showHashSuffix) return ""
    return meshPeerSuffix(peerID)
}

internal fun disambiguatedMeshDisplayName(
    peerID: String,
    displayName: String,
    duplicateBaseNames: Set<String>,
): String {
    val baseName = splitSuffix(displayName.trim()).first
    val showSuffix = canonicalNickname(baseName) in duplicateBaseNames
    return baseName + meshIdentitySuffix(peerID, displayName, showSuffix)
}

/**
 * A bare `anon` label means the geohash heartbeat has not announced a username yet. The transport
 * may append a `#abcd` disambiguator, which does not turn it into an announced name. Names such as
 * `anon1234`, `anonymous`, and `anonracer` are real announced usernames.
 */
internal fun isUnannouncedNickname(displayName: String): Boolean {
    val base = splitSuffix(displayName.trim()).first
    return base.equals("anon", ignoreCase = true)
}
