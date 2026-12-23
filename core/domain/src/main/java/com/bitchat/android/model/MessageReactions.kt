package com.bitchat.android.model

import java.text.BreakIterator

data class ParsedReaction(val targetShortID: String, val emoji: String)

/** One emoji under a message: how many people chose it, and whether this user is one of them. */
data class MessageReaction(val emoji: String, val count: Int, val isMine: Boolean)

/** Reactions by target message ID, plus the control messages that must not be shown as text. */
data class ReactionSummary(
    val byMessageID: Map<String, List<MessageReaction>>,
    val controlMessageIDs: Set<String>
) {
    companion object {
        val EMPTY = ReactionSummary(emptyMap(), emptySet())
    }
}

/** A conversation as it is shown: the messages people wrote, and the reactions on them. */
data class ReactionTimeline(
    val messages: List<BitchatMessage>,
    val summary: ReactionSummary
)

/**
 * Wire format for emoji reactions, shared with iOS `MessageInteractionCodec.parseReaction`.
 *
 * A reaction is an ordinary message whose whole content is
 * `[react:<first 8 characters of the target message ID>:<emoji>]`. Sending the same one again
 * removes it.
 */
object MessageReactionCodec {
    val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🔥")

    private const val PREFIX = "[react:"
    private const val SUFFIX = "]"
    internal const val SENT_TARGET_LENGTH = 8
    private const val MAX_TARGET_CHARACTERS = 16
    private const val MAX_EMOJI_CHARACTERS = 4

    fun encode(emoji: String, targetID: String): String =
        "$PREFIX${targetID.take(SENT_TARGET_LENGTH)}:${emoji.trim()}$SUFFIX"

    /** Exactly the iOS rules, so both apps agree on what is a reaction and what is text. */
    fun parse(content: String): ParsedReaction? {
        // Nearly every message is rejected here, without allocating.
        val start = content.indexOfFirst { !SwiftText.isWhitespaceOrNewline(it) }
        if (start < 0 || !content.startsWith(PREFIX, start)) return null

        val trimmed = SwiftText.trimWhitespaceAndNewlines(content)
        if (!trimmed.startsWith(PREFIX) || !trimmed.endsWith(SUFFIX)) return null
        if (trimmed.length < PREFIX.length + SUFFIX.length) return null
        val fields = trimmed.substring(PREFIX.length, trimmed.length - SUFFIX.length)
        val separator = fields.indexOf(':')
        if (separator < 0) return null
        val target = fields.substring(0, separator)
        val emoji = fields.substring(separator + 1)
        if (target.isEmpty() || characterCount(target) > MAX_TARGET_CHARACTERS) return null
        if (emoji.isEmpty() || characterCount(emoji) > MAX_EMOJI_CHARACTERS) return null
        return ParsedReaction(target, emoji)
    }

    /** The reaction carried by [message], or null when it should be shown as a normal message. */
    fun parse(message: BitchatMessage): ParsedReaction? =
        if (message.type != BitchatMessageType.Message || message.sender == SYSTEM_SENDER) null
        else parse(message.content)

    fun isReaction(message: BitchatMessage): Boolean = parse(message) != null

    /** User-perceived characters, which is what Swift's `String.count` counts. */
    private fun characterCount(text: String): Int {
        val characters = BreakIterator.getCharacterInstance().apply { setText(text) }
        var count = 0
        while (characters.next() != BreakIterator.DONE) count++
        return count
    }

    const val SYSTEM_SENDER = "system"
}

/** Which message a reaction names, by the ID every device knows it by. */
object ReactionTargets {
    private val MESH_PEER_ID = Regex("[0-9a-fA-F]{16}")

    /**
     * The ID other devices know [message] by, or null when they share none and a reaction could
     * never reach it: public media and files and raw private media, whose ID each device invents,
     * and an own location-channel message that has not been published yet.
     */
    fun targetID(message: BitchatMessage): String? {
        if (message.sender == MessageReactionCodec.SYSTEM_SENDER) return null
        if (message.type != BitchatMessageType.Message) {
            // Private photos and voice notes share an ID with the other end, whether sent over the
            // mesh or the internet; other media does not.
            return message.wireMessageID ?: message.id.takeIf {
                message.isPrivate && PrivateMediaMessageIdentity.isStableID(it)
            }
        }
        val sender = message.senderPeerID
        return when {
            MessageReactionCodec.isReaction(message) -> null
            message.wireMessageID != null -> message.wireMessageID
            message.isBridged && !message.bridgeRadioMessageIdHint.isNullOrBlank() ->
                message.bridgeRadioMessageIdHint
            message.isPrivate -> message.id
            sender == null || sender.startsWith(OWN_GEOHASH_SENDER_PREFIX) -> null
            MESH_PEER_ID.matches(sender) ->
                MeshMessageIdentity.stableID(sender, message.timestamp.time, message.content)
            else -> message.id
        }
    }

    internal fun shortKey(id: String): String =
        id.take(MessageReactionCodec.SENT_TARGET_LENGTH).lowercase()

    /** Local echoes in location channels carry this instead of the per-geohash public key. */
    internal const val OWN_GEOHASH_SENDER_PREFIX = "geohash:"
}

/**
 * Who sent a reaction, for deciding whether a second identical one takes the first back.
 *
 * Never the nickname alone while an ID exists: anyone can pick somebody else's name. In a
 * one-to-one chat the other person's ID changes with the transport (mesh or Nostr), so everyone
 * who is not this user is the same person there. A group holds many people, so there each member
 * is their own peer ID.
 */
internal sealed interface Reactor {
    data object Me : Reactor
    data object OtherPerson : Reactor
    data class Key(val value: String) : Reactor

    companion object {
        fun of(
            message: BitchatMessage,
            isOwn: (BitchatMessage) -> Boolean,
            isGroup: Boolean = false
        ): Reactor = when {
            isOwn(message) -> Me
            message.isPrivate && !isGroup -> OtherPerson
            else -> Key(
                (message.senderNostrPubkey ?: message.senderPeerID)?.lowercase()
                    ?: "name:${message.sender}"
            )
        }
    }
}

/** How reactions accumulate over a conversation: each repeat by the same person toggles it. */
object ReactionHistory {
    /**
     * Whether [message] took back a reaction, given the [conversation] it belongs to (which may
     * already contain it). [isGroup] is true for a group conversation.
     */
    fun isRemoval(
        message: BitchatMessage,
        conversation: List<BitchatMessage>,
        isOwn: (BitchatMessage) -> Boolean,
        isGroup: Boolean = false
    ): Boolean {
        val reaction = MessageReactionCodec.parse(message) ?: return false
        val reactor = Reactor.of(message, isOwn, isGroup)
        val earlier = conversation.filter { it.id != message.id }
        return standsAfter(earlier, reaction, reactor, isOwn, isGroup)
    }

    /**
     * The newest message worth previewing in a conversation list, from [messages] in order. A
     * reaction that was taken back is skipped together with its removal.
     */
    fun latestForPreview(
        messages: List<BitchatMessage>,
        isOwn: (BitchatMessage) -> Boolean,
        isGroup: Boolean = false
    ): BitchatMessage? {
        val last = messages.lastOrNull() ?: return null
        if (!MessageReactionCodec.isReaction(last)) return last
        return messages.lastOrNull { candidate ->
            val reaction = MessageReactionCodec.parse(candidate) ?: return@lastOrNull true
            standsAfter(
                messages, reaction, Reactor.of(candidate, isOwn, isGroup), isOwn, isGroup
            )
        } ?: last
    }

    /** Whether [reactor]'s [reaction] is in place after [messages]: an odd number of sends. */
    private fun standsAfter(
        messages: List<BitchatMessage>,
        reaction: ParsedReaction,
        reactor: Reactor,
        isOwn: (BitchatMessage) -> Boolean,
        isGroup: Boolean = false
    ): Boolean = messages.count { candidate ->
        MessageReactionCodec.parse(candidate)?.matches(reaction) == true &&
            Reactor.of(candidate, isOwn, isGroup) == reactor
    } % 2 == 1

    internal fun ParsedReaction.matches(other: ParsedReaction): Boolean =
        emoji == other.emoji && targetShortID.equals(other.targetShortID, ignoreCase = true)
}

/**
 * Folds reaction messages into per-message counts.
 *
 * Keep one per visible conversation: public mesh IDs are hashes, and the instance remembers them
 * so a timeline is not rehashed for every arrival.
 */
class ReactionAggregator {
    private val sharedIDs = HashMap<String, String>()

    /**
     * [messages] without their reaction messages, and the reactions those carried. [isGroup] is
     * true for a group conversation.
     */
    fun timeline(
        messages: List<BitchatMessage>,
        isOwn: (BitchatMessage) -> Boolean,
        isGroup: Boolean = false
    ): ReactionTimeline {
        val summary = summarize(messages, isOwn, isGroup)
        val visible = if (summary.controlMessageIDs.isEmpty()) messages
        else messages.filterNot { it.id in summary.controlMessageIDs }
        return ReactionTimeline(visible, summary)
    }

    fun summarize(
        messages: List<BitchatMessage>,
        isOwn: (BitchatMessage) -> Boolean,
        isGroup: Boolean = false
    ): ReactionSummary {
        val reactions = messages.mapNotNull { message ->
            MessageReactionCodec.parse(message)?.let { message to it }
        }
        if (reactions.isEmpty()) return ReactionSummary.EMPTY

        // Every reaction is hidden, including one whose target is not here, as on iOS.
        val controlIDs = reactions.mapTo(HashSet()) { it.first.id }
        val wanted = reactions.mapTo(HashSet()) { ReactionTargets.shortKey(it.second.targetShortID) }
        val targets = HashMap<String, Pair<BitchatMessage, String>>()
        if (sharedIDs.size > MAX_REMEMBERED_IDS) sharedIDs.clear()
        for (message in messages) {
            if (message.id in controlIDs) continue
            // An own location-channel message gets its shared ID later, so a miss is not cached.
            val sharedID = message.wireMessageID
                ?: sharedIDs[message.id]
                ?: ReactionTargets.targetID(message)?.also { sharedIDs[message.id] = it }
                ?: continue
            val key = ReactionTargets.shortKey(sharedID)
            if (key in wanted) {
                val existing = targets[key]
                if (existing == null || !message.isBridged || existing.first.isBridged) {
                    targets[key] = message to sharedID
                }
            }
        }

        // Insertion order keeps chips in the order the emoji were first used.
        val reactors = HashMap<String, LinkedHashMap<String, MutableSet<Reactor>>>()
        for ((message, reaction) in reactions) {
            val (target, sharedID) =
                targets[ReactionTargets.shortKey(reaction.targetShortID)] ?: continue
            if (!sharedID.startsWith(reaction.targetShortID, ignoreCase = true)) continue
            val chosenBy = reactors
                .getOrPut(target.id) { LinkedHashMap() }
                .getOrPut(reaction.emoji) { HashSet() }
            val reactor = Reactor.of(message, isOwn, isGroup)
            if (!chosenBy.add(reactor)) chosenBy.remove(reactor)
        }

        return ReactionSummary(
            byMessageID = reactors.mapNotNull { (messageID, byEmoji) ->
                byEmoji
                    .filterValues { it.isNotEmpty() }
                    .map { (emoji, chosenBy) ->
                        MessageReaction(emoji, chosenBy.size, Reactor.Me in chosenBy)
                    }
                    .takeIf { it.isNotEmpty() }
                    ?.let { messageID to it }
            }.toMap(),
            controlMessageIDs = controlIDs
        )
    }

    private companion object {
        const val MAX_REMEMBERED_IDS = 4_000
    }
}

/** Which messages this user sent, for telling their reactions from everyone else's. */
object OwnMessages {
    /**
     * Matches by the current peer ID, a location-channel echo, or, in a one-to-one chat only,
     * the nickname: the peer ID changes between sessions, and a stored chat holds only two
     * people. In public chats anyone can take a nickname, so it proves nothing there.
     */
    fun matcher(myPeerID: String, nickname: String?): (BitchatMessage) -> Boolean = { message ->
        val sender = message.senderPeerID
        sender?.equals(myPeerID, ignoreCase = true) == true ||
            sender?.startsWith(ReactionTargets.OWN_GEOHASH_SENDER_PREFIX) == true ||
            (message.isPrivate && !nickname.isNullOrEmpty() && message.sender == nickname)
    }
}

/** Text handling that must match Swift exactly where both apps hash or compare the result. */
object SwiftText {
    /** `String.trimmingCharacters(in: .whitespacesAndNewlines)`. */
    fun trimWhitespaceAndNewlines(text: String): String = text.trim(::isWhitespaceOrNewline)

    /** `String.trimmingCharacters(in: .whitespaces)`: spaces and tab, but not line breaks. */
    fun trimWhitespaces(text: String): String = text.trim(::isWhitespace)

    /** Swift's `CharacterSet.whitespaces`: Unicode space separators and tab. */
    fun isWhitespace(char: Char): Boolean =
        char == '\t' || Character.getType(char).toByte() == Character.SPACE_SEPARATOR

    /** Swift's `CharacterSet.whitespacesAndNewlines`: Unicode spaces, tab and line breaks. */
    fun isWhitespaceOrNewline(char: Char): Boolean = when (char) {
        '\t', '\n', '\u000B', '\u000C', '\r', '\u0085' -> true
        else -> when (Character.getType(char).toByte()) {
            Character.SPACE_SEPARATOR,
            Character.LINE_SEPARATOR,
            Character.PARAGRAPH_SEPARATOR -> true
            else -> false
        }
    }
}
