package com.bitchat.android.chat

import java.util.*

data class GeoPerson(
    val id: String,           // pubkey hex (lowercased) - matches iOS
    val displayName: String,  // nickname with #suffix - matches iOS
    val lastSeen: Date        // activity timestamp - matches iOS
)

/**
 * Names that require a short identity suffix, calculated across both people sections.
 *
 * Matching is case-insensitive to mirror geohash chat's nickname collision handling.
 */
internal fun duplicateGeohashBaseNames(people: List<GeoPerson>): Set<String> =
    people
        .groupingBy { canonicalNicknameBase(it.displayName) }
        .eachCount()
        .filterValues { it > 1 }
        .keys

/**
 * The same `#abcd` disambiguator used by geohash chat.
 *
 * Presence rows normally carry only a base nickname, so derive the suffix from the full Nostr
 * public key when a collision exists. Announced suffixes cannot override that identity.
 */
internal fun geohashIdentitySuffix(person: GeoPerson, showHashSuffix: Boolean): String {
    if (!showHashSuffix) return ""
    return "#${person.id.takeLast(4)}"
}

internal fun disambiguatedGeohashDisplayName(
    person: GeoPerson,
    duplicateBaseNames: Set<String>,
): String {
    val baseName = splitSuffix(person.displayName.trim()).first
    val showSuffix = canonicalNicknameBase(baseName) in duplicateBaseNames
    return baseName + geohashIdentitySuffix(person, showSuffix)
}
