package com.bitchat.android.ui.chat

import android.app.Application
import com.bitchat.android.R
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.chat.PrivateChatManager
import com.bitchat.android.chat.VerificationHandler
import com.bitchat.android.chat.session.GeohashSession
import com.bitchat.android.chat.session.PrivateChatSession
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.language.appStrings
import com.bitchat.android.services.DataManager
import com.bitchat.android.ui.people.BlockedPerson
import com.bitchat.android.ui.people.blockedPeopleFrom
import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Blocks people from the public chat, and says who is blocked by which of their identities. */
@ActivityRetainedScoped
class BlockList @Inject constructor(
    private val application: Application,
    private val dataManager: DataManager,
    private val messageManager: MessageManager,
    private val privateChatManager: PrivateChatManager,
    private val verificationHandler: VerificationHandler,
    private val geohashSession: GeohashSession,
    private val privateChatSession: PrivateChatSession
) {
    /**
     * Block a bridged `#mesh` author by their authenticated Nostr pubkey so subsequent bridged and
     * geohash events from that sender are suppressed without touching local mesh peers.
     */
    fun blockBridgedUser(targetNickname: String, pubkeyHex: String) {
        if (pubkeyHex.isBlank()) return
        geohashSession.blockPubkey(pubkeyHex)
        messageManager.addSystemMessage(application.appStrings().get(R.string.cmd_blocked, targetNickname))
    }

    /** Blocks whoever wrote from [peerID], also once they are gone, and says so in the chat. */
    fun blockMeshUser(targetNickname: String, peerID: String) {
        if (!privateChatSession.blockPerson(peerID)) return
        messageManager.addSystemMessageToActiveTimeline(
            application.appStrings().get(R.string.cmd_blocked, targetNickname)
        )
    }

    /** Everyone behind the block lists, whichever identity they were blocked by. */
    internal suspend fun blockedPeople(): List<BlockedPerson> = withContext(Dispatchers.Default) {
        fun nameOf(conversationID: String?) = conversationID?.let(verificationHandler::knownPeerName)
        blockedPeopleFrom(
            fingerprints = dataManager.blockedUsers,
            pubkeys = dataManager.geohashBlockedUsers,
            pubkeysOf = { fingerprint ->
                ContactIdentityResolver.contactConversationIdForFingerprint(fingerprint)
                    ?.let(privateChatManager::nostrPubkeysOf)
                    .orEmpty()
            },
            nameOfFingerprint = {
                nameOf(ContactIdentityResolver.contactConversationIdForFingerprint(it))
            },
            nameOfPubkey = { pubkey ->
                nameOf("nostr_${pubkey.take(16)}")
                    ?: geohashSession.displayNameForNostrPubkeyUI(pubkey).takeUnless { it == "anon" }
            }
        )
    }

    internal fun unblock(person: BlockedPerson) {
        person.fingerprint
            ?.let(ContactIdentityResolver::contactConversationIdForFingerprint)
            ?.let { privateChatSession.unblockPerson(it) }
        person.pubkey?.let(geohashSession::unblockPubkey)
    }

    /** Every Nostr key on the block list, in lowercase hex. */
    fun nostrPubkeys(): Set<String> =
        dataManager.geohashBlockedUsers.mapTo(HashSet()) { it.lowercase() }
}
