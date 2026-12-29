package com.bitchat.android.groups

import android.content.Context
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.noise.NoiseSession
import com.bitchat.android.services.AppStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The part of [GroupEnvironment] that every app with a mesh has in common. */
abstract class MeshGroupEnvironment(
    protected val context: Context,
    protected val host: GroupEngineHost
) : GroupEnvironment {
    protected val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    protected val liveVoice by lazy { LiveVoiceManager.getInstance(context) }
    private var identities: SecureIdentityStateManager? = null

    protected abstract val mesh: GroupMesh

    override val nowMs: Long get() = System.currentTimeMillis()

    override val myPeerID: String get() = mesh.myPeerID

    override fun myFingerprint(): String? =
        mesh.getIdentityFingerprint().lowercase().takeIf(BitchatGroup.FINGERPRINT::matches)

    override fun mySigningKey(): ByteArray? = mesh.getSigningPublicKey()?.takeIf { it.size == 32 }

    override fun sign(data: ByteArray): ByteArray? = mesh.signData(data)

    /** Drops everything that belongs to the identity a panic wipe is about to erase. */
    open fun forget() {
        identities = null
    }

    // People

    /** Everyone on the mesh with a secure session, by fingerprint. */
    protected fun meshContacts(): LinkedHashMap<String, GroupContact> {
        val contacts = LinkedHashMap<String, GroupContact>()
        val transport = mesh
        transport.getPeerNicknames().forEach { (peerID, nickname) ->
            val fingerprint = fingerprintOf(peerID) ?: return@forEach
            val peer = transport.getPeerInfo(peerID) ?: return@forEach
            val proven = identities().getAuthenticatedPeerState(fingerprint)
            contacts[fingerprint] = GroupContact(
                fingerprint,
                proven?.signingPublicKey ?: peer.signingPublicKey?.takeIf { it.size == 32 },
                nickname,
                GroupSupport.from(
                    peer.capabilities ?: proven?.capabilities, peer.hasVerifiedAnnouncement
                ),
                isOnMesh = true,
                nostrPubkeyHex = favoriteNostrPubkeyHex(fingerprint)
            )
        }
        return contacts
    }

    override fun contacts(): List<GroupContact> {
        val ownFingerprint = myFingerprint()
        return meshContacts().values
            .filter { it.fingerprint != ownFingerprint && !isBlocked(it.fingerprint) }
    }

    /** Fingerprint proven by the peer's current Noise session. */
    fun fingerprintOf(peerID: String): String? {
        val transport = mesh
        if (!transport.hasEstablishedSession(peerID)) return null
        return transport.getPeerFingerprint(peerID)?.lowercase()
            ?.takeIf(BitchatGroup.FINGERPRINT::matches)
    }

    override fun connectedPeerID(fingerprint: String): String? {
        val peerID = peerID(fingerprint)
        return peerID.takeIf { isInRange(it) && fingerprintOf(it) == fingerprint }
    }

    override fun requestSession(fingerprint: String) = requestSessionWithPeer(peerID(fingerprint))

    fun requestSessionsWithNearbyPeers() {
        mesh.getPeerNicknames().keys.filter { it != myPeerID }.forEach(::requestSessionWithPeer)
    }

    private fun requestSessionWithPeer(peerID: String) {
        val transport = mesh
        if (!isInRange(peerID) || transport.hasEstablishedSession(peerID)) return
        if (transport.getSessionState(peerID) is NoiseSession.NoiseSessionState.Handshaking) return
        transport.initiateNoiseHandshake(peerID)
    }

    private fun isInRange(peerID: String): Boolean = mesh.getPeerInfo(peerID)?.isConnected == true

    /** Mesh peer IDs are the first 16 characters of the fingerprint. */
    private fun peerID(fingerprint: String): String = fingerprint.take(16)

    protected fun identities(): SecureIdentityStateManager =
        identities ?: SecureIdentityStateManager(context).also { identities = it }

    // Transports

    override fun sendState(payload: ByteArray, kind: PendingState, peerID: String) = when (kind) {
        PendingState.INVITE -> mesh.sendGroupInvite(payload, peerID)
        PendingState.KEY_UPDATE -> mesh.sendGroupKeyUpdate(payload, peerID)
    }

    /** Requires a peer ID from [connectedPeerID]. */
    fun sendVoiceFrame(peerID: String, packet: ByteArray) = mesh.sendVoiceFrame(peerID, packet)

    /** Requires a peer ID from [connectedPeerID]. */
    fun sendMiniAppFrame(frame: ByteArray, peerID: String) = mesh.sendMiniAppFrame(frame, peerID)

    override fun broadcastMessage(payload: ByteArray, recordForGossip: Boolean) =
        mesh.broadcastGroupMessage(payload, recordForGossip)

    /** Sends a beacon to whoever is near, from a random [senderID]. */
    fun broadcastCrewBeacon(beacon: ByteArray, senderID: ByteArray) =
        mesh.broadcastCrewBeacon(beacon, senderID)

    // Conversations

    override fun appendMessage(conversationID: String, message: BitchatMessage): Boolean =
        AppStateStore.addPrivateMessage(conversationID, message)

    override fun absorbLiveVoice(conversationID: String, message: BitchatMessage): Boolean =
        liveVoice.absorbFinalizedGroupNote(conversationID, message)

    override fun absorbLiveVoice(
        conversationID: String,
        message: BitchatMessage,
        onIncompleteRecovery: ((BitchatMessage) -> Unit)?
    ): Boolean = liveVoice.absorbFinalizedGroupNote(conversationID, message, onIncompleteRecovery)

    override fun conversation(conversationID: String): List<BitchatMessage> =
        AppStateStore.privateMessages.value[conversationID].orEmpty()

    override fun setDeliveryStatus(messageID: String, status: DeliveryStatus) =
        AppStateStore.updatePrivateMessageStatus(messageID, status)

    override fun addSystemMessage(text: String) {
        AppStateStore.addPublicMessage(BitchatMessage.appNotice(text))
    }

    override fun schedule(delayMs: Long, action: () -> Unit): GroupEnvironment.Cancellable {
        val job = background.launch {
            delay(delayMs)
            host.post(action)
        }
        return GroupEnvironment.Cancellable(job::cancel)
    }
}
