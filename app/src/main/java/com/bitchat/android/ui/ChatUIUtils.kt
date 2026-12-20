package com.bitchat.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.ui.theme.BASE_FONT_SIZE
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.colorForPeer
import java.text.SimpleDateFormat
import java.text.Normalizer
import java.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Utility functions for ChatScreen UI components
 * Extracted from ChatScreen.kt for better organization
 */

/** Opacity applied to the `#abcd` disambiguation suffix so the readable name dominates. */
internal const val SUFFIX_ALPHA = ChatVisualTokens.SenderSuffixAlpha

/** Compact transcript timestamp; seconds add noise without helping conversation scanning. */
internal const val CHAT_TIMESTAMP_PATTERN = "HH:mm"

/** Background opacity for a mention chip referring to somebody else. */
internal const val MENTION_CHIP_ALPHA = ChatVisualTokens.HighlightAlpha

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

private val HASHTAG_TOKEN_REGEX = Regex("#([a-zA-Z0-9_]+)")
private const val EMAIL_LOCAL_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_%+"
private const val URL_TRAILING_PUNCTUATION = ".,;:!?'\""

/**
 * Get RSSI-based color for signal strength visualization
 */
fun getRSSIColor(rssi: Int): Color {
    return when {
        rssi >= -50 -> Color(0xFF00FF00) // Bright green
        rssi >= -60 -> Color(0xFF80FF00) // Green-yellow
        rssi >= -70 -> Color(0xFFFFFF00) // Yellow
        rssi >= -80 -> Color(0xFFFF8000) // Orange
        else -> Color(0xFFFF4444) // Red
    }
}

/** Thin space (U+2009) separating a display name from its `#abcd` disambiguation suffix. */
internal const val SUFFIX_THIN_SPACE = " "

/**
 * Build the sender label shown above the first message of a group.
 *
 * Renders `@name` plus a dimmed `#abcd` suffix, separated by a thin space. The name carries
 * a `nickname_click` annotation for everyone except yourself.
 */
fun formatTextMessageSender(
    message: BitchatMessage,
    currentUserNickname: String,
    myPeerID: String,
    palette: PaperPalette
): AnnotatedString {
    val builder = AnnotatedString.Builder()
    val isSelf = message.isFromSelf(currentUserNickname, myPeerID)
    val senderColor = if (isSelf) {
        palette.accentOrange
    } else {
        colorForPeer(peerIdentityForMessage(message), palette)
    }
    val senderWeight = FontWeight.SemiBold
    val (baseName, suffix) = splitSuffix(message.sender)

    builder.pushStyle(
        SpanStyle(
            color = senderColor,
            fontSize = ChatVisualTokens.MatrixBodyFontSize,
            fontWeight = senderWeight
        )
    )
    builder.append("@")
    val nicknameStart = builder.length
    builder.append(truncateNickname(baseName))
    val nicknameEnd = builder.length
    if (!isSelf) {
        builder.addStringAnnotation(
            tag = "nickname_click",
            annotation = message.originalSender ?: message.sender,
            start = nicknameStart,
            end = nicknameEnd
        )
    }
    builder.pop()

    if (suffix.isNotEmpty()) {
        builder.append(SUFFIX_THIN_SPACE)
        builder.pushStyle(
            SpanStyle(
                color = senderColor.copy(alpha = SUFFIX_ALPHA),
                fontSize = ChatVisualTokens.MatrixBodyFontSize,
                fontWeight = FontWeight.Normal
            )
        )
        builder.append(suffix)
        builder.pop()
    }

    return builder.toAnnotatedString()
}

/**
 * Build the compact timestamp and optional proof-of-work label.
 *
 * Used standalone by media rows; text messages get the same span appended inline to the end of
 * their body via [appendBodyTimestamp].
 */
fun formatTextMessageMetadata(
    message: BitchatMessage,
    timeFormatter: SimpleDateFormat = SimpleDateFormat(CHAT_TIMESTAMP_PATTERN, Locale.getDefault())
): AnnotatedString {
    val builder = AnnotatedString.Builder()
    builder.pushStyle(
        SpanStyle(
            color = Color.Gray.copy(alpha = 0.7f),
            fontSize = (BASE_FONT_SIZE - 4).sp
        )
    )
    builder.append(timeFormatter.format(message.timestamp))
    message.powDifficulty?.takeIf { it > 0 }?.let { bits ->
        builder.append(" ⛨${bits}b")
    }
    builder.pop()
    return builder.toAnnotatedString()
}

/**
 * Append the timestamp (and optional PoW difficulty) directly after the message body so it
 * trails the final words rather than occupying its own column.
 *
 * Deliberately carries no click annotation: the timestamp is decoration, and making it
 * tappable would create dead zones inside the message body.
 */
private fun appendTimestampText(
    builder: AnnotatedString.Builder,
    message: BitchatMessage,
    timeFormatter: SimpleDateFormat
) {
    builder.append("  ")
    builder.append(timeFormatter.format(message.timestamp))
    message.powDifficulty?.takeIf { it > 0 }?.let { bits ->
        builder.append(" ⛨${bits}b")
    }
}

private fun appendBodyTimestamp(
    builder: AnnotatedString.Builder,
    message: BitchatMessage,
    palette: PaperPalette,
    timeFormatter: SimpleDateFormat,
) {
    builder.pushStyle(
        SpanStyle(
            color = palette.inkFaint,
            fontSize = ChatVisualTokens.SystemTimeFontSize,
            fontWeight = FontWeight.Normal,
        )
    )
    appendTimestampText(builder, message, timeFormatter)
    builder.pop()
}

private fun appendMutedTimestamp(
    builder: AnnotatedString.Builder,
    message: BitchatMessage,
    contentColor: Color,
    timeFormatter: SimpleDateFormat,
) {
    builder.pushStyle(
        SpanStyle(
            color = contentColor.copy(alpha = ChatVisualTokens.MutedTextAlpha),
            fontSize = ChatVisualTokens.SystemTimeFontSize,
            fontWeight = FontWeight.Normal,
        )
    )
    appendTimestampText(builder, message, timeFormatter)
    builder.pop()
}

/**
 * Build the message body: neutral text with mention/URL/geohash accents, followed by an inline
 * trailing timestamp.
 *
 * Body text is intentionally neutral rather than peer-colored. Colour is reserved for
 * `@names`, which is what makes a busy channel scannable.
 */
fun formatTextMessageBody(
    message: BitchatMessage,
    currentUserNickname: String,
    palette: PaperPalette,
    contentColor: Color,
    linkColor: Color,
    mentionPeerIdentities: Map<String, PeerIdentity> = emptyMap(),
    timeFormatter: SimpleDateFormat = SimpleDateFormat(CHAT_TIMESTAMP_PATTERN, Locale.getDefault()),
    includeTimestamp: Boolean = true,
    /**
     * True when the body sits on an ink card (the user's own Soft Paper bubble). Peer hues have
     * too little contrast on ink, so mentions render in the content colour on a light chip.
     */
    onInk: Boolean = false,
): AnnotatedString {
    val builder = AnnotatedString.Builder()

    appendIOSFormattedContent(
        builder = builder,
        content = message.content,
        currentUserNickname = currentUserNickname,
        palette = palette,
        contentColor = contentColor,
        linkColor = linkColor,
        mentionPeerIdentities = mentionPeerIdentities,
        onInk = onInk,
    )

    if (includeTimestamp) {
        appendBodyTimestamp(builder, message, palette, timeFormatter)
    }
    return builder.toAnnotatedString()
}

/**
 * Build a system / background-action line, e.g. `// Tor started. Routing all chats… 11:09:56`.
 *
 * The `//` prefix reads as machine narration in a monospace context and is far quieter than
 * the previous `* italic asterisk *` treatment, which competed with real messages.
 */
fun formatSystemMessage(
    message: BitchatMessage,
    contentColor: Color,
    timeFormatter: SimpleDateFormat = SimpleDateFormat(CHAT_TIMESTAMP_PATTERN, Locale.getDefault())
): AnnotatedString {
    val builder = AnnotatedString.Builder()
    builder.pushStyle(
        SpanStyle(
            color = contentColor.copy(alpha = ChatVisualTokens.MutedTextAlpha),
            fontSize = ChatVisualTokens.SystemActionFontSize,
            fontWeight = FontWeight.Medium,
        )
    )
    builder.append("// ")
    builder.append(message.content)
    builder.pop()

    appendMutedTimestamp(builder, message, contentColor, timeFormatter)
    return builder.toAnnotatedString()
}

/**
 * Header line for media (image / audio / file) rows.
 *
 * Matches the text-message treatment: `@name#abcd` with no angle brackets, followed by an
 * inline trailing timestamp. Media rows have no body text to trail, so the timestamp sits on
 * the same line as the name.
 */
fun formatMessageHeaderAnnotatedString(
    message: BitchatMessage,
    currentUserNickname: String,
    myPeerID: String,
    palette: PaperPalette,
    contentColor: Color,
    timeFormatter: SimpleDateFormat = SimpleDateFormat(CHAT_TIMESTAMP_PATTERN, Locale.getDefault()),
    includeSender: Boolean = true
): AnnotatedString {
    val builder = AnnotatedString.Builder()
    val isSelf = message.isFromSelf(currentUserNickname, myPeerID)

    if (message.sender == "system") {
        return formatSystemMessage(message, contentColor, timeFormatter)
    }

    if (includeSender) {
        val baseColor = if (isSelf) {
            palette.accentOrange
        } else {
            colorForPeer(peerIdentityForMessage(message), palette)
        }
        val (baseName, suffix) = splitSuffix(message.sender)

        builder.pushStyle(
            SpanStyle(
                color = baseColor,
                fontSize = ChatVisualTokens.MatrixBodyFontSize,
                fontWeight = FontWeight.SemiBold,
            )
        )
        builder.append("@")
        val nicknameStart = builder.length
        builder.append(truncateNickname(baseName))
        val nicknameEnd = builder.length
        if (!isSelf) {
            builder.addStringAnnotation(
                tag = "nickname_click",
                annotation = (message.originalSender ?: message.sender),
                start = nicknameStart,
                end = nicknameEnd
            )
        }
        builder.pop()

        if (suffix.isNotEmpty()) {
            builder.append(SUFFIX_THIN_SPACE)
            builder.pushStyle(
                SpanStyle(
                    color = baseColor.copy(alpha = SUFFIX_ALPHA),
                    fontSize = ChatVisualTokens.MatrixBodyFontSize,
                    fontWeight = FontWeight.Normal,
                )
            )
            builder.append(suffix)
            builder.pop()
        }
    }

    appendMutedTimestamp(builder, message, contentColor, timeFormatter)
    return builder.toAnnotatedString()
}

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
        .filterNot { it.sender == "system" }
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

/**
 * A bare `anon` label means the geohash heartbeat has not announced a username yet. The transport
 * may append a `#abcd` disambiguator, which does not turn it into an announced name. Names such as
 * `anon1234`, `anonymous`, and `anonracer` are real announced usernames.
 */
internal fun isUnannouncedNickname(displayName: String): Boolean {
    val base = splitSuffix(displayName.trim()).first
    return base.equals("anon", ignoreCase = true)
}

/**
 * iOS-style content formatting with proper hashtag and mention handling.
 *
 * Redesign notes:
 *  - Plain text renders in Material `onSurface`; colour is reserved for `@mentions`,
 *    links and geohashes.
 *  - Mentions get a tinted background chip so they read as a distinct token inside a sentence.
 *    The chip is tinted by *the mentioned peer's* colour, not the sender's, so `@alice` looks
 *    the same everywhere she is referenced.
 *  - Neither "self" nor "you were mentioned" bolds the whole body any more. Bolding entire
 *    paragraphs was the single biggest source of visual noise in the old layout; the mention
 *    chip carries that emphasis instead.
 */
private fun appendIOSFormattedContent(
    builder: AnnotatedString.Builder,
    content: String,
    currentUserNickname: String,
    palette: PaperPalette,
    contentColor: Color,
    linkColor: Color,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    onInk: Boolean = false,
) {
    // Sizes are inherited from the text style, so the same spans serve the sans Soft Paper
    // transcript and the mono Matrix one.
    val plainStyle = SpanStyle(
        color = contentColor,
        fontWeight = FontWeight.Normal
    )
    // Plain sentences are the common case. Compiling a hashtag pattern and
    // running the URL detector on them dominated row formatting.
    if (content.indexOf('@') < 0 && content.indexOf('#') < 0 &&
        content.indexOf('.') < 0 && content.indexOf(':') < 0
    ) {
        if (content.isNotEmpty()) {
            builder.pushStyle(plainStyle)
            builder.append(content)
            builder.pop()
        }
        return
    }

    val hashtagMatches = HASHTAG_TOKEN_REGEX.findAll(content).toList()
    val mentionMatches = MENTION_TOKEN_REGEX.findAll(content).toList()
    
    // Combine and sort matches, but exclude hashtags that overlap with mentions
    val mentionRanges = mentionMatches.map { it.range }
    fun overlapsMention(range: IntRange): Boolean {
        return mentionRanges.any { mentionRange ->
            range.first < mentionRange.last && range.last > mentionRange.first
        }
    }
    
    val allMatches = mutableListOf<Pair<IntRange, String>>()
    
    // Add hashtag matches that don't overlap with mentions
    for (match in hashtagMatches) {
        if (!overlapsMention(match.range)) {
            allMatches.add(match.range to "hashtag")
        }
    }
    
    // Add mention matches that are not the domain half of an email address.
    for (match in mentionMatches) {
        val before = content.getOrNull(match.range.first - 1)
        if (before != null && before in EMAIL_LOCAL_CHARS) continue
        allMatches.add(match.range to "mention")
    }

    // Add standalone geohash matches (e.g., "#9q") that are not part of another word
    // We use MessageSpecialParser to find exact ranges; then merge with existing ranges avoiding overlaps
    val geoMatches = MessageSpecialParser.findStandaloneGeohashes(content)
    for (gm in geoMatches) {
        val range = gm.start until gm.endExclusive
        if (!overlapsMention(range)) {
            allMatches.add(range to "geohash")
        }
    }

    // Add URL matches (http/https/www/bare domains). Exclude overlaps with mentions.
    val urlMatches = MessageSpecialParser.findUrls(content)
    for (um in urlMatches) {
        val range = um.start until um.endExclusive
        if (!overlapsMention(range)) {
            allMatches.add(range to "url")
        }
    }

    // Remove generic hashtag matches that overlap with detected geohash ranges to avoid duplicate rendering
    fun rangesOverlap(a: IntRange, b: IntRange): Boolean {
        return a.first < b.last && a.last > b.first
    }
    val urlRanges = allMatches.filter { it.second == "url" }.map { it.first }
    val geoRanges = allMatches.filter { it.second == "geohash" }.map { it.first }
    if (geoRanges.isNotEmpty() || urlRanges.isNotEmpty()) {
        val iterator = allMatches.listIterator()
        while (iterator.hasNext()) {
            val (range, type) = iterator.next()
            // Remove generic hashtags that overlap with geohashes or URLs, and geohashes that overlap with URLs
            val overlapsGeo = geoRanges.any { rangesOverlap(range, it) }
            val overlapsUrl = urlRanges.any { rangesOverlap(range, it) }
            if ((type == "hashtag" && (overlapsGeo || overlapsUrl)) || (type == "geohash" && overlapsUrl)) iterator.remove()
        }
    }
    
    allMatches.sortBy { it.first.first }

    val linkStyle = SpanStyle(
        color = linkColor,
        fontWeight = FontWeight.Medium,
        textDecoration = TextDecoration.Underline
    )

    var lastEnd = 0

    for ((range, type) in allMatches) {
        // Add text before match
        if (lastEnd < range.first) {
            val beforeText = content.substring(lastEnd, range.first)
            if (beforeText.isNotEmpty()) {
                builder.pushStyle(plainStyle)
                builder.append(beforeText)
                builder.pop()
            }
        }
        
        // Add styled match
        val matchText = content.substring(range.first, range.last + 1)
        when (type) {
            "mention" -> {
                // iOS-style mention with hashtag suffix support
                val mentionWithoutAt = matchText.removePrefix("@")
                val (mBase, mSuffix) = splitSuffix(mentionWithoutAt)

                // Mentions targeting you are the one thing worth shouting about.
                val isMentionToMe = mBase == currentUserNickname
                val mentionColor = if (onInk) {
                    contentColor
                } else if (isMentionToMe) {
                    palette.accentOrange
                } else {
                    colorForMention(
                        mention = mentionWithoutAt,
                        mentionPeerIdentities = mentionPeerIdentities,
                        palette = palette,
                    )
                }
                val chipAlpha = if (isMentionToMe) MENTION_CHIP_ALPHA_SELF else MENTION_CHIP_ALPHA
                val mentionWeight = if (isMentionToMe || onInk) FontWeight.Bold else FontWeight.SemiBold

                // A single outer span carrying the background makes the chip render as one
                // continuous rectangle. On solid ink bubbles skip the rectangular highlight so
                // mentions don't show a harsh unpadded grey box inside rounded bubbles.
                val displayBase = "@${truncateNickname(mBase)}"
                val isolated = RtlBidiHelper.isolateLtr(displayBase + mSuffix)
                val tokenStart = builder.length + 1
                builder.append(isolated)
                val tokenEnd = builder.length - 1
                val baseEnd = tokenStart + displayBase.length

                if (!onInk) {
                    builder.addStyle(
                        SpanStyle(background = mentionColor.copy(alpha = chipAlpha)),
                        start = tokenStart,
                        end = tokenEnd
                    )
                }
                builder.addStyle(
                    SpanStyle(
                        color = mentionColor,
                        fontWeight = mentionWeight
                    ),
                    start = tokenStart,
                    end = baseEnd
                )

                // Hashtag suffix in lighter color
                if (mSuffix.isNotEmpty()) {
                    builder.addStyle(
                        SpanStyle(
                            color = mentionColor.copy(alpha = SUFFIX_ALPHA),
                            fontWeight = mentionWeight
                        ),
                        start = baseEnd,
                        end = tokenEnd
                    )
                }
            }
            "hashtag" -> {
                // Render general hashtags like normal content
                builder.pushStyle(plainStyle)
                builder.append(RtlBidiHelper.isolateLtr(matchText))
                builder.pop()
            }
            else -> {
                if (type == "geohash") {
                    // Style geohash as a link and add click annotation
                    builder.pushStyle(linkStyle)
                    val isolated = RtlBidiHelper.isolateLtr(matchText)
                    val start = builder.length + 1
                    builder.append(isolated)
                    val end = builder.length - 1
                    val geohash = matchText.removePrefix("#").lowercase()
                    builder.addStringAnnotation(
                        tag = "geohash_click",
                        annotation = geohash,
                        start = start,
                        end = end
                    )
                    builder.pop()
                } else if (type == "url") {
                    // Keep wrapping punctuation outside the LTR isolate and link style,
                    // while preserving balanced delimiters inside URLs (e.g. Wikipedia paths).
                    val (linkText, trailing) = splitTrailingUrlPunctuation(matchText)
                    if (linkText.isEmpty()) {
                        builder.pushStyle(plainStyle)
                        builder.append(matchText)
                        builder.pop()
                    } else {
                        builder.pushStyle(linkStyle)
                        val isolated = RtlBidiHelper.isolateLtr(linkText)
                        val start = builder.length + 1
                        builder.append(isolated)
                        val end = builder.length - 1
                        builder.addStringAnnotation(
                            tag = "url_click",
                            annotation = linkText,
                            start = start,
                            end = end
                        )
                        builder.pop()
                        if (trailing.isNotEmpty()) {
                            builder.pushStyle(plainStyle)
                            builder.append(trailing)
                            builder.pop()
                        }
                    }
                } else {
                    // Fallback: treat as normal text
                    builder.pushStyle(plainStyle)
                    builder.append(matchText)
                    builder.pop()
                }
            }
        }
        
        lastEnd = range.last + 1
    }
    
    // Add remaining text
    if (lastEnd < content.length) {
        val remainingText = content.substring(lastEnd)
        builder.pushStyle(plainStyle)
        builder.append(remainingText)
        builder.pop()
    }
}

private fun splitTrailingUrlPunctuation(url: String): Pair<String, String> {
    var end = url.length
    while (end > 0) {
        val last = url[end - 1]
        val shouldTrim = when (last) {
            in URL_TRAILING_PUNCTUATION -> true
            ')' -> countChar(url, ')', end) > countChar(url, '(', end)
            ']' -> countChar(url, ']', end) > countChar(url, '[', end)
            '}' -> countChar(url, '}', end) > countChar(url, '{', end)
            else -> false
        }
        if (!shouldTrim) break
        end--
    }
    return url.substring(0, end) to url.substring(end)
}

private fun countChar(text: String, target: Char, endExclusive: Int): Int {
    var count = 0
    for (i in 0 until endExclusive) {
        if (text[i] == target) count++
    }
    return count
}
