package com.bitchat.android.ui

import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.CrewGroupPins
import com.bitchat.android.groups.CrewMemberPin
import com.bitchat.android.groups.CrewRadarStore
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.ReactionHistory
import com.bitchat.android.model.mediaFileName
import com.bitchat.android.services.PrivateMessageArrivalOrder

/**
 * Presence-independent presentation state for every retained private conversation, whether with
 * one person or, when [group] is set, with a private group.
 */
internal data class ConversationSummary(
    val conversationID: String,
    val displayName: String,
    val unreadCount: Int,
    val latestMessageAt: Long,
    val latestActivityOrder: Long,
    val latestMessageType: BitchatMessageType,
    val latestMessagePreview: String,
    /** Emoji of the latest message when it is a reaction; shown instead of the preview. */
    val latestReaction: String? = null,
    val latestMessageIsOutgoing: Boolean = false,
    val latestDeliveryStatus: DeliveryStatus? = null,
    val transport: DirectMessageTransport,
    val nostrPubkey: String?,
    val identityAliases: Set<String>,
    val isConnected: Boolean = false,
    val connectedPeerID: String? = null,
    val sourceGeohash: String? = null,
    val isPinned: Boolean = false,
    val isMuted: Boolean = false,
    val draft: String? = null,
    val group: BitchatGroup? = null,
    /** Who wrote the previewed message. Set only for groups, and not for system notices. */
    val latestSenderName: String? = null,
    /** A group we were added to and have not opened yet. */
    val isNewGroup: Boolean = false,
    /** Members of the group who ask for help right now, the latest first. */
    val crewAlerts: List<CrewMemberPin> = emptyList()
) {
    /** False for a group nobody has written to yet. */
    val hasMessages: Boolean get() = group == null || latestActivityOrder != NO_MESSAGES

    companion object {
        const val NO_MESSAGES = -1L
    }
}

internal fun buildConversationSummaries(
    unreadConversationIDs: Set<String>,
    privateChats: Map<String, List<BitchatMessage>>,
    currentUserIdentifiers: Set<String>,
    canonicalize: (String) -> String,
    isMessageRead: (BitchatMessage) -> Boolean,
    persistedUnreadCounts: Map<String, Int> = emptyMap(),
    /** Shown when no message or contact names the other side; never an internal ID. */
    unnamedLabel: String = "Unknown"
): List<ConversationSummary> {
    if (privateChats.isEmpty()) return emptyList()

    val currentUsers = currentUserIdentifiers
        .filter(String::isNotBlank)
        .mapTo(mutableSetOf()) { it.lowercase() }
    val unreadCanonicalIDs = unreadConversationIDs
        .mapTo(mutableSetOf()) { canonicalize(it).lowercase() }
    val unreadCountsByCanonicalID = persistedUnreadCounts.entries
        .groupingBy { canonicalize(it.key).lowercase() }
        .fold(0) { total, entry -> total + entry.value }
    val aliasesByCanonicalID = linkedMapOf<String, MutableSet<String>>()
    val messagesByCanonicalID = linkedMapOf<String, MutableList<BitchatMessage>>()
    val displayCanonicalIDByNormalized = linkedMapOf<String, String>()

    privateChats.forEach { (sourceID, messages) ->
        val canonicalID = canonicalize(sourceID)
        val normalizedID = canonicalID.lowercase()
        displayCanonicalIDByNormalized.putIfAbsent(normalizedID, canonicalID)
        aliasesByCanonicalID
            .getOrPut(normalizedID) { linkedSetOf() }
            .add(sourceID)
        messagesByCanonicalID
            .getOrPut(normalizedID) { mutableListOf() }
            .addAll(messages)
    }

    return messagesByCanonicalID.mapNotNull { (normalizedConversationID, sourceMessages) ->
        val conversationID =
            displayCanonicalIDByNormalized.getValue(normalizedConversationID)
        val messages = sourceMessages.distinctBy { it.id }
        if (messages.isEmpty()) return@mapNotNull null

        val latest = messages.maxWithOrNull(messageArrivalOrder) ?: return@mapNotNull null
        fun isOutgoing(message: BitchatMessage): Boolean =
            message.sender.lowercase() in currentUsers ||
                message.senderPeerID?.lowercase() in currentUsers

        val preview = previewedMessage(messages, latest, ::isOutgoing)

        val incoming = messages.filterNot {
            isOutgoing(it) || it.isAppNotice
        }
        val latestIncoming = incoming.maxWithOrNull(messageArrivalOrder)
        val canonicalUnread = conversationID.lowercase() in unreadCanonicalIDs
        val persistedUnreadCount = unreadCountsByCanonicalID[conversationID.lowercase()] ?: 0
        val unreadCount = maxOf(
            persistedUnreadCount,
            if (canonicalUnread && incoming.isNotEmpty()) {
                incoming.count { !isMessageRead(it) }.coerceAtLeast(1)
            } else {
                0
            }
        )
        val aliases = aliasesByCanonicalID[normalizedConversationID].orEmpty()
        val nostrPubkey = latestIncoming?.senderNostrPubkey ?: latest.senderNostrPubkey
        val isNostrConversation = nostrPubkey != null ||
            aliases.any(::isNostrConversationKey) ||
            isNostrConversationKey(conversationID)
        val displayName = latestIncoming
            ?.sender
            ?.takeIf { it.isNotBlank() }
            ?: latest.recipientNickname
                ?.takeIf { it.isNotBlank() }
            ?: latest.sender.takeIf {
                it.isNotBlank() && it !in currentUsers && !latest.isAppNotice
            }
            ?: unnamedLabel

        ConversationSummary(
            conversationID = conversationID,
            displayName = displayName,
            unreadCount = unreadCount,
            latestMessageAt = latest.receivedAt(),
            latestActivityOrder = latest.arrivalOrder(),
            latestMessageType = preview.type,
            latestMessagePreview = preview.conversationPreview(),
            latestReaction = MessageReactionCodec.parse(preview)?.emoji,
            latestMessageIsOutgoing = isOutgoing(preview),
            latestDeliveryStatus = preview.deliveryStatus,
            transport = if (isNostrConversation) {
                DirectMessageTransport.NOSTR
            } else {
                DirectMessageTransport.MESH
            },
            nostrPubkey = nostrPubkey,
            identityAliases = (aliases + conversationID)
                .mapTo(mutableSetOf()) { it.lowercase() }
        )
    }
}

/**
 * One summary for every group, including those without messages yet, which count as active since
 * they were created or joined.
 */
internal fun buildGroupConversationSummaries(
    groups: List<BitchatGroup>,
    newGroupIDs: Set<String>,
    addedAtMs: Map<String, Long>,
    unreadConversationIDs: Set<String>,
    privateChats: Map<String, List<BitchatMessage>>,
    myPeerID: String,
    myNickname: String,
    persistedUnreadCounts: Map<String, Int> = emptyMap(),
    crewPins: Map<String, CrewGroupPins> = emptyMap(),
    myFingerprint: String = ""
): List<ConversationSummary> = groups.map { group ->
    val conversationID = group.peerID
    val messages = privateChats[conversationID].orEmpty()
    val memberIDs = group.members.mapTo(HashSet()) { it.fingerprint.take(GROUP_SENDER_ID_LENGTH) }

    // Our own peer ID changes between sessions and members can share a nickname, so a nickname
    // match only counts when no member is known by the sender's ID.
    fun isOutgoing(message: BitchatMessage): Boolean =
        message.senderPeerID.equals(myPeerID, ignoreCase = true) ||
            (message.sender == myNickname && message.senderPeerID?.lowercase() !in memberIDs)

    val latest = messages.maxWithOrNull(messageArrivalOrder)
    val preview = latest?.let { previewedMessage(messages, it, ::isOutgoing, isGroup = true) }
    ConversationSummary(
        conversationID = conversationID,
        displayName = group.name,
        unreadCount = maxOf(
            persistedUnreadCounts[conversationID] ?: 0,
            if (conversationID in unreadConversationIDs && messages.isNotEmpty()) 1 else 0
        ),
        latestMessageAt = latest?.receivedAt() ?: addedAtMs[conversationID] ?: 0,
        latestActivityOrder = latest?.arrivalOrder() ?: ConversationSummary.NO_MESSAGES,
        latestMessageType = preview?.type ?: BitchatMessageType.Message,
        latestMessagePreview = preview?.conversationPreview().orEmpty(),
        latestReaction = preview?.let(MessageReactionCodec::parse)?.emoji,
        latestMessageIsOutgoing = preview != null && isOutgoing(preview),
        latestDeliveryStatus = preview?.deliveryStatus,
        transport = DirectMessageTransport.MESH,
        nostrPubkey = null,
        identityAliases = setOf(conversationID),
        group = group,
        latestSenderName = preview?.takeUnless { it.isAppNotice }?.sender?.takeIf(String::isNotBlank),
        isNewGroup = conversationID in newGroupIDs,
        crewAlerts = crewPins[conversationID]?.let { pins ->
            val members = group.members.mapTo(HashSet()) { it.fingerprint }
            CrewRadarStore.urgent(pins.values.filter { it.fingerprint in members }, myFingerprint)
        }.orEmpty()
    )
}

private fun BitchatMessage.arrivalOrder(): Long =
    PrivateMessageArrivalOrder.sequenceOf(id) ?: timestamp.time

private fun BitchatMessage.receivedAt(): Long =
    PrivateMessageArrivalOrder.receivedAtOf(id) ?: timestamp.time

private val messageArrivalOrder =
    compareBy<BitchatMessage> { it.arrivalOrder() }.thenBy { it.id }

/** [latest], or what came before it when it is a reaction that was taken back. */
private fun previewedMessage(
    messages: List<BitchatMessage>,
    latest: BitchatMessage,
    isOutgoing: (BitchatMessage) -> Boolean,
    isGroup: Boolean = false
): BitchatMessage {
    // Order only matters when a reaction is newest, so ordinary conversations skip the sort.
    if (!MessageReactionCodec.isReaction(latest)) return latest
    return ReactionHistory.latestForPreview(
        messages.sortedWith(messageArrivalOrder), isOutgoing, isGroup
    ) ?: latest
}

internal fun resolveConversationDisplayName(
    fallbackName: String,
    connectedPeerID: String?,
    peerNicknames: Map<String, String>,
    resolvedContactName: String?,
    persistedDisplayName: String?,
    geohashNicknames: Map<String, String> = emptyMap(),
    nostrPubkey: String? = null,
    identityAliases: Set<String> = emptySet()
): String {
    fun String?.usableName(): String? = this?.takeUnless {
        it.isBlank() || it.equals("Unknown", ignoreCase = true)
    }

    fun String?.announcedName(): String? = usableName()?.takeUnless {
        it.equals("anon", ignoreCase = true)
    }

    val liveName = connectedPeerID?.let { peerID ->
        peerNicknames[peerID]
            ?: peerNicknames.entries
                .firstOrNull { (candidateID, _) ->
                    candidateID.equals(peerID, ignoreCase = true)
                }
                ?.value
    }
    return liveName.usableName()
        ?: geohashNickname(nostrPubkey, identityAliases, geohashNicknames).announcedName()
        ?: resolvedContactName.usableName()
        ?: persistedDisplayName.usableName()
        ?: fallbackName
}

internal fun projectGeohashConversationNames(people: List<GeoPerson>): Map<String, String> {
    val duplicateNames = duplicateGeohashBaseNames(people)
    return buildMap {
        for (person in people) {
            val name = disambiguatedGeohashDisplayName(person, duplicateNames)
            val baseName = splitSuffix(name).first
            if (baseName.isNotBlank() &&
                !baseName.equals("anon", ignoreCase = true) &&
                !baseName.equals("Unknown", ignoreCase = true)
            ) {
                put(person.id.lowercase(), name)
            }
        }
    }
}

/**
 * Builds the ordered peer/alias display-name map for persistence.
 * Geohash aliases come first so live mesh peer nicknames always take precedence
 * for dual-transport contacts that resolve to the same canonical conversation.
 */
internal fun buildConnectedConversationDisplayNames(
    peerNicknames: Map<String, String>,
    connectedPeers: Collection<String>,
    geohashConversationNames: Map<String, String>
): Map<String, String> {
    val geohashAliases = geohashConversationNames.entries.map { (pubkey, name) ->
        "nostr_${pubkey.take(16)}" to name
    }
    val meshNames = connectedPeers.mapNotNull { peerID ->
        peerNicknames[peerID]?.let { peerID to it }
    }
    return (geohashAliases + meshNames).toMap()
}

/**
 * Location-channel nicknames live on the Nostr pubkey, not on the last private message.
 * The open chat already reads that cache. The conversation row has to use it too, or a
 * rename that never sent a new DM stays stuck on the old sender name.
 */
private fun geohashNickname(
    nostrPubkey: String?,
    identityAliases: Set<String>,
    geohashNicknames: Map<String, String>
): String? {
    if (geohashNicknames.isEmpty()) return null
    val keys = buildList {
        nostrPubkey?.lowercase()?.let(::add)
        identityAliases.forEach { alias ->
            val normalized = alias.lowercase()
            if (normalized.startsWith("nostr_")) add(normalized.removePrefix("nostr_"))
        }
    }
    keys.forEach { key ->
        geohashNicknames[key]?.let { return it }
        if (key.length in 8..63) {
            geohashNicknames.entries
                .firstOrNull { (pubkey, _) -> pubkey.startsWith(key) }
                ?.value
                ?.let { return it }
        }
    }
    return null
}

/**
 * A group where someone asks for help comes first, then what is pinned, then the rest by latest
 * activity alone, so people and groups share one timeline.
 */
internal fun sortConversationSummaries(
    conversations: List<ConversationSummary>
): List<ConversationSummary> = conversations.sortedWith(
    compareByDescending<ConversationSummary> { it.crewAlerts.firstOrNull()?.checkIn?.sentAtMs ?: 0L }
        .thenByDescending { it.isPinned }
        .thenByDescending { it.latestMessageAt }
        .thenByDescending { it.latestActivityOrder }
        .thenBy { it.displayName.lowercase() }
        .thenBy { it.conversationID }
)

private fun isNostrConversationKey(value: String): Boolean =
    value.startsWith("nostr_") || value.startsWith("nostr:")

private fun BitchatMessage.conversationPreview(): String {
    val preview = when (type) {
        // A reply previews what its author wrote, not the quote, as on iOS.
        BitchatMessageType.Message -> actionLineOf(this)
            ?: com.bitchat.android.model.MessageReplyCodec.bodyOf(content)
        else -> mediaFileName
    }
    return preview
        .replace(CONVERSATION_PREVIEW_WHITESPACE, " ")
        .trim()
        .take(MAX_CONVERSATION_PREVIEW_LENGTH)
}

private val CONVERSATION_PREVIEW_WHITESPACE = Regex("\\s+")
private const val MAX_CONVERSATION_PREVIEW_LENGTH = 240
/** Group messages carry this much of the author's fingerprint as their sender ID. */
private const val GROUP_SENDER_ID_LENGTH = 16
