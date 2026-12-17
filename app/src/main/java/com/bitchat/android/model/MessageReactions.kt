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

/**
 * Wire format for emoji reactions, shared with iOS `MessageInteractionCodec`.
 *
 * A reaction is an ordinary message whose whole content is
 * `[react:<first 8 characters of the target message ID>:<emoji>]`. Sending the same one again
 * removes it.
 */
object MessageReactionCodec {
    val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🔥")

    private const val PREFIX = "[react:"
    private const val SENT_TARGET_LENGTH = 8
    private const val MAX_TARGET_LENGTH = 16
    private const val MAX_EMOJI_CHARACTERS = 4
    /** Keeps stacks of combining marks, which count as a single character, out of the chips. */
    private const val MAX_CODE_POINTS = 80
    private val MESH_PEER_ID = Regex("[0-9a-fA-F]{16}")

    fun encode(emoji: String, targetID: String): String =
        "$PREFIX${targetID.take(SENT_TARGET_LENGTH)}:${emoji.trim()}]"

    fun parse(content: String): ParsedReaction? {
        // Nearly every message is rejected here, without allocating.
        val start = content.indexOfFirst { !it.isWhitespace() }
        if (start < 0 || !content.startsWith(PREFIX, start)) return null
        if (content.length > MAX_CODE_POINTS * 2) return null
        if (content.codePointCount(0, content.length) > MAX_CODE_POINTS) return null

        val trimmed = content.trim()
        if (!trimmed.endsWith("]")) return null
        val fields = trimmed.substring(PREFIX.length, trimmed.length - 1)
        val separator = fields.indexOf(':')
        if (separator !in 1..MAX_TARGET_LENGTH) return null
        val target = fields.substring(0, separator)
        val emoji = fields.substring(separator + 1)
        if (emoji.isEmpty() || characterCount(emoji) > MAX_EMOJI_CHARACTERS) return null
        // A forged mention or prose must stay a visible, filterable message.
        if (fields.any { it == '@' || it.isWhitespace() }) return null
        return ParsedReaction(target, emoji)
    }

    /** The reaction carried by [message], or null when it should be shown as a normal message. */
    fun parse(message: BitchatMessage): ParsedReaction? =
        if (message.type != BitchatMessageType.Message || message.sender == "system") null
        else parse(message.content)

    fun isReaction(message: BitchatMessage): Boolean = parse(message) != null

    /**
     * The ID other devices know [message] by, or null when they share none and a reaction could
     * never reach it: public media and files, whose ID each device invents, and an own
     * location-channel message that has not been published yet.
     */
    fun targetID(message: BitchatMessage): String? {
        if (message.sender == "system") return null
        if (message.type != BitchatMessageType.Message) {
            // Private photos and voice notes share an ID with the other end; other media does not.
            return message.id.takeIf {
                message.isPrivate && PrivateMediaMessageIdentity.isStableID(it)
            }
        }
        val sender = message.senderPeerID
        return when {
            isReaction(message) -> null
            message.wireMessageID != null -> message.wireMessageID
            message.isPrivate -> message.id
            sender == null || sender.startsWith(OWN_GEOHASH_SENDER_PREFIX) -> null
            MESH_PEER_ID.matches(sender) ->
                MeshMessageIdentity.stableID(sender, message.timestamp.time, message.content)
            else -> message.id
        }
    }

    /**
     * Whether [message] took back a reaction, given the [conversation] it belongs to (which may
     * already contain it). Only meaningful for one-to-one conversations.
     */
    fun isRemoval(message: BitchatMessage, conversation: List<BitchatMessage>): Boolean {
        val reaction = parse(message) ?: return false
        val earlier = conversation.count { candidate ->
            candidate.id != message.id &&
                candidate.senderPeerID == message.senderPeerID &&
                parse(candidate)?.matches(reaction) == true
        }
        return earlier % 2 == 1
    }

    /**
     * The newest message worth previewing in a conversation list, from [messages] in order. A
     * reaction that was taken back is skipped together with its removal.
     */
    fun latestForPreview(messages: List<BitchatMessage>): BitchatMessage? {
        val last = messages.lastOrNull() ?: return null
        if (!isReaction(last)) return last
        return messages.lastOrNull { candidate ->
            val reaction = parse(candidate) ?: return@lastOrNull true
            messages.count {
                it.senderPeerID == candidate.senderPeerID && parse(it)?.matches(reaction) == true
            } % 2 == 1
        } ?: last
    }

    internal fun shortKey(id: String): String = id.take(SENT_TARGET_LENGTH).lowercase()

    private fun ParsedReaction.matches(other: ParsedReaction): Boolean =
        emoji == other.emoji && targetShortID.equals(other.targetShortID, ignoreCase = true)

    private fun characterCount(text: String): Int {
        val characters = BreakIterator.getCharacterInstance().apply { setText(text) }
        var count = 0
        while (characters.next() != BreakIterator.DONE) count++
        return count
    }

    /** Local echoes in location channels carry this instead of the per-geohash public key. */
    internal const val OWN_GEOHASH_SENDER_PREFIX = "geohash:"
}

/**
 * Folds reaction messages into per-message counts.
 *
 * Keep one per visible conversation: public mesh IDs are hashes, and the instance remembers them
 * so a timeline is not rehashed for every arrival.
 */
class ReactionAggregator {
    private val sharedIDs = HashMap<String, String>()

    fun summarize(messages: List<BitchatMessage>, myPeerID: String): ReactionSummary {
        val reactions = messages.mapNotNull { message ->
            MessageReactionCodec.parse(message)?.let { message to it }
        }
        if (reactions.isEmpty()) return ReactionSummary.EMPTY

        val controlIDs = reactions.mapTo(HashSet()) { it.first.id }
        val wanted = reactions.mapTo(HashSet()) { MessageReactionCodec.shortKey(it.second.targetShortID) }
        val targets = HashMap<String, Pair<BitchatMessage, String>>()
        if (sharedIDs.size > MAX_REMEMBERED_IDS) sharedIDs.clear()
        for (message in messages) {
            if (message.id in controlIDs) continue
            // An own location-channel message gets its shared ID later, so a miss is not cached.
            val sharedID = message.wireMessageID
                ?: sharedIDs[message.id]
                ?: MessageReactionCodec.targetID(message)?.also { sharedIDs[message.id] = it }
                ?: continue
            val key = MessageReactionCodec.shortKey(sharedID)
            if (key in wanted) targets[key] = message to sharedID
        }

        // Insertion order keeps chips in the order the emoji were first used.
        val actors = HashMap<String, LinkedHashMap<String, MutableSet<String>>>()
        for ((message, reaction) in reactions) {
            val (target, sharedID) =
                targets[MessageReactionCodec.shortKey(reaction.targetShortID)] ?: continue
            if (!sharedID.startsWith(reaction.targetShortID, ignoreCase = true)) continue
            val chosenBy = actors
                .getOrPut(target.id) { LinkedHashMap() }
                .getOrPut(reaction.emoji) { HashSet() }
            val actor = actorKey(message, myPeerID)
            if (!chosenBy.add(actor)) chosenBy.remove(actor)
        }

        return ReactionSummary(
            byMessageID = actors.mapNotNull { (messageID, byEmoji) ->
                byEmoji
                    .filterValues { it.isNotEmpty() }
                    .map { (emoji, chosenBy) -> MessageReaction(emoji, chosenBy.size, ME in chosenBy) }
                    .takeIf { it.isNotEmpty() }
                    ?.let { messageID to it }
            }.toMap(),
            controlMessageIDs = controlIDs
        )
    }

    /** Never the nickname alone while an ID exists: anyone can pick somebody else's name. */
    private fun actorKey(message: BitchatMessage, myPeerID: String): String {
        val sender = message.senderPeerID
        return when {
            sender != null && sender.equals(myPeerID, ignoreCase = true) -> ME
            sender != null && sender.startsWith(MessageReactionCodec.OWN_GEOHASH_SENDER_PREFIX) -> ME
            // The other person's ID changes with the transport (mesh or Nostr), so in a
            // one-to-one chat everyone who is not me is the same person.
            message.isPrivate -> "peer"
            else -> (message.senderNostrPubkey ?: sender)?.lowercase() ?: "name:${message.sender}"
        }
    }

    private companion object {
        const val ME = "me"
        const val MAX_REMEMBERED_IDS = 4_000
    }
}
