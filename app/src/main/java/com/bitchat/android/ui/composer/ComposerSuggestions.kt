package com.bitchat.android.ui.composer

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.bitchat.android.R
import com.bitchat.android.bridge.BridgeUiState
import com.bitchat.android.chat.CommandSuggestion
import com.bitchat.android.chat.isUnannouncedNickname
import com.bitchat.android.chat.GeoPerson
import com.bitchat.android.chat.canonicalNicknameBase
import com.bitchat.android.chat.disambiguatedGeohashDisplayName
import com.bitchat.android.chat.disambiguatedMeshDisplayName
import com.bitchat.android.chat.duplicateGeohashBaseNames
import com.bitchat.android.chat.duplicateMeshBaseNames
import com.bitchat.android.chat.splitSuffix
import com.bitchat.android.groups.BitchatGroup
import java.util.Locale

/*
 * What a composer offers while something is typed: people for an `@`, commands for a `/`.
 *
 * Every chat has the same composer, so all of this is a function of the text in it and of who can
 * be mentioned there. Nothing is kept outside the composer that is being typed into.
 */

// MARK: - Mentions

/** The `@name` being typed: [start] is the `@`, [end] is where the word stops. */
@Immutable
internal data class MentionQuery(val start: Int, val end: Int, val text: String)

/**
 * The mention the cursor is in, or null. It can be anywhere in the text, not only at its end. An
 * `@` inside a word, as in an email address, starts none.
 */
internal fun mentionQueryAt(value: TextFieldValue): MentionQuery? {
    if (!value.selection.collapsed) return null
    val text = value.text
    val cursor = value.selection.start
    var start = cursor
    while (start > 0 && text[start - 1] != '@') {
        if (text[start - 1].isWhitespace()) return null
        start--
    }
    if (start == 0) return null
    val at = start - 1
    if (at > 0 && (text[at - 1].isLetterOrDigit() || text[at - 1] == '_')) return null
    var end = cursor
    while (end < text.length && (text[end].isLetterOrDigit() || text[end] == '_' || text[end] == '#')) end++
    return MentionQuery(start = at, end = end, text = text.substring(start, cursor))
}

/** Puts [nickname] in place of what was typed of it. The rest of the message stays. */
internal fun completeMention(value: TextFieldValue, query: MentionQuery, nickname: String): TextFieldValue {
    val before = value.text.substring(0, query.start)
    val after = value.text.substring(query.end)
    val mention = "@$nickname"
    // One space follows a mention, and the cursor goes behind it.
    val spaced = if (after.startsWith(' ')) after else " $after"
    return TextFieldValue(
        text = before + mention + spaced,
        selection = TextRange(before.length + mention.length + 1)
    )
}

/** Adds a mention to what is written so far, for a tap on a name in the conversation. */
internal fun appendMention(value: TextFieldValue, nickname: String): TextFieldValue {
    val separator = if (value.text.isEmpty() || value.text.last().isWhitespace()) "" else " "
    val text = "${value.text}$separator@$nickname "
    return TextFieldValue(text = text, selection = TextRange(text.length))
}

/**
 * The people to offer for [query], keeping the order of [candidates] but putting names that start
 * with it before names that only contain it.
 *
 * Keeps autocomplete useful in crowded channels: a bare `anon` identity has not announced a
 * username and is not actionable. Names such as `anon1234` are announced usernames and remain
 * valid mention targets.
 */
internal fun filterMentionCandidates(candidates: List<String>, query: String): List<String> {
    val matching = candidates.asSequence()
        .map(String::trim)
        .filter(String::isNotEmpty)
        .filterNot(::isUnannouncedNickname)
        .filter { nickname -> nickname.contains(query, ignoreCase = true) }
        .distinctBy { nickname -> nickname.lowercase(Locale.ROOT) }
        .toList()
    val (starting, containing) = matching.partition { it.startsWith(query, ignoreCase = true) }
    return starting + containing
}

/**
 * Mesh @-mention candidates excluding self and blocked peers, adding the same
 * `#xxxx` suffix the people list shows when two peers share a name.
 */
internal fun meshMentionCandidates(
    peerNicknames: Map<String, String>,
    myPeerID: String,
    isPeerBlocked: (String) -> Boolean
): List<String> {
    val duplicateNames = duplicateMeshBaseNames(peerNicknames)
    return peerNicknames.mapNotNull { (peerID, name) ->
        if (peerID == myPeerID || isPeerBlocked(peerID)) null
        else disambiguatedMeshDisplayName(peerID, name, duplicateNames)
    }.sortedWith(String.CASE_INSENSITIVE_ORDER)
}

/** People writing into `#mesh` from across the bridge, unless this phone keeps to nearby. */
internal fun bridgedMentionCandidates(
    bridge: BridgeUiState,
    isPubkeyBlocked: (String) -> Boolean
): List<String> {
    if (!bridge.enabled || bridge.nearbyOnly) return emptyList()
    return bridge.participants
        .filterNot { isPubkeyBlocked(it.pubkey) }
        .mapNotNull { it.nickname }
        .sortedWith(String.CASE_INSENSITIVE_ORDER)
}

/** People in a location channel, without this user and without blocked people. */
internal fun geohashMentionCandidates(
    people: List<GeoPerson>,
    myNickname: String?,
    isPubkeyBlocked: (String) -> Boolean
): List<String> {
    val present = people.filterNot { isPubkeyBlocked(it.id) }
    val duplicateNames = duplicateGeohashBaseNames(present)
    return present.mapNotNull { person ->
        val baseName = splitSuffix(person.displayName).first
        val isMyName = baseName.equals(myNickname, ignoreCase = true) &&
            canonicalNicknameBase(baseName) !in duplicateNames
        if (isMyName) null else disambiguatedGeohashDisplayName(person, duplicateNames)
    }.sortedWith(String.CASE_INSENSITIVE_ORDER)
}

/** Everyone else in a private group. */
internal fun groupMentionCandidates(group: BitchatGroup, myFingerprint: String): List<String> =
    group.members
        .filterNot { it.fingerprint.equals(myFingerprint, ignoreCase = true) }
        .map { it.nickname }
        .sortedWith(String.CASE_INSENSITIVE_ORDER)

// MARK: - Commands

/** Where a command is typed, which decides what is on offer. */
@Immutable
data class CommandContext(
    /** A joined `#channel`. */
    val isChannel: Boolean = false,
    /** A chat with one person or a private group. */
    val isPrivate: Boolean = false,
    /** A location channel, or a chat with someone met in one. */
    val isLocation: Boolean = false
)

private val Commands = listOf(
    CommandSuggestion("/clear", description = R.string.command_clear, nextStep = R.string.command_clear_next),
    CommandSuggestion("/hug", description = R.string.command_hug, nextStep = R.string.command_name_next),
    CommandSuggestion(
        "/j", listOf("/join"),
        description = R.string.command_join, nextStep = R.string.command_join_next
    ),
    CommandSuggestion("/pay", description = R.string.command_pay, nextStep = R.string.command_pay_next),
    CommandSuggestion("/slap", description = R.string.command_slap, nextStep = R.string.command_name_next),
    CommandSuggestion("/unblock", description = R.string.command_unblock, nextStep = R.string.command_name_next),
    CommandSuggestion(
        "/block", listOf("/ban"),
        description = R.string.command_block, nextStep = R.string.command_name_next, isListed = false
    ),
    CommandSuggestion(
        "/channels",
        description = R.string.command_channels, nextStep = R.string.command_channels_next, isListed = false
    ),
    CommandSuggestion(
        "/group",
        description = R.string.command_group, nextStep = R.string.command_group_next, isListed = false
    ),
    CommandSuggestion(
        "/m", listOf("/msg"),
        description = R.string.command_message, nextStep = R.string.command_message_next, isListed = false
    ),
    CommandSuggestion(
        "/w",
        description = R.string.command_who, nextStep = R.string.command_who_next, isListed = false
    )
)

/** Only inside a channel. */
private val PasswordCommand = CommandSuggestion(
    "/pass", description = R.string.command_pass, nextStep = R.string.command_pass_next
)

private fun availableCommands(context: CommandContext): List<CommandSuggestion> {
    val all = if (context.isChannel) Commands + PasswordCommand else Commands
    return all.filterNot {
        (it.command == "/pay" && !context.isPrivate && context.isLocation) ||
            (it.command == "/group" && context.isLocation)
    }
}

/** The commands to offer for [input], or the chosen one with what to type next. */
internal fun suggestCommands(input: String, context: CommandContext): List<CommandSuggestion> {
    if (!input.startsWith("/")) return emptyList()
    val typed = input.lowercase(Locale.ROOT)
    val word = typed.trimEnd()
    return if (typed != word && !word.contains(' ')) {
        // The command is there and nothing follows it yet: say what comes next.
        availableCommands(context).filter { it.answersTo(word) }.map { it.copy(isChosen = true) }
    } else {
        availableCommands(context).filter { it.isListed && it.startsWith(typed) }.sortedBy { it.command }
    }
}

private fun CommandSuggestion.answersTo(name: String) = command == name || name in aliases

private fun CommandSuggestion.startsWith(input: String) =
    command.startsWith(input) || aliases.any { it.startsWith(input) }
