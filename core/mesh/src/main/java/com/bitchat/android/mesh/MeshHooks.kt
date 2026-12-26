package com.bitchat.android.mesh

import com.bitchat.android.favorites.FavoriteControlMessage
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.RoutedPacket

/** What a transport or the app adds to the shared behavior of [MeshCore]. */
data class MeshHooks(
    /**
     * Reflects a decoded message into transport-owned state before delegate dispatch.
     * Return false to suppress all downstream effects for a rejected message.
     */
    val onMessageReceived: ((BitchatMessage) -> Boolean)? = null,
    /** An accepted message arrived and no delegate is attached to show it. */
    val onMessageWithoutScreen: ((BitchatMessage) -> Unit)? = null,
    /** A verified announcement was accepted; runs before it is recorded for gossip. */
    val onAnnounceProcessed: ((RoutedPacket, isFirst: Boolean) -> Unit)? = null,
    val onPeerListUpdated: ((List<String>) -> Unit)? = null,
    val onPeerRemoved: ((peerID: String) -> Unit)? = null,
    /** A Noise handshake completed; the address and link are set when it came over a direct link. */
    val onKeyExchangeCompleted: (
        (peerID: String, directRelayAddress: String?, ingressLinkID: String?) -> Unit
    )? = null,
    /** A peer's Noise session is about to be dropped because it no longer decrypts. */
    val onSessionRemoved: ((peerID: String) -> Unit)? = null,
    val onDeliveryAckReceived: ((messageID: String, peerID: String) -> Unit)? = null,
    val onReadReceiptReceived: ((messageID: String, peerID: String) -> Unit)? = null,
    /** Return true when the receipt was delivered some other way. */
    val readReceiptInterceptor: ((messageID: String, recipientPeerID: String) -> Boolean)? = null,
    val onReadReceiptSent: ((messageID: String) -> Unit)? = null,
    val announcementNicknameProvider: (() -> String?)? = null,
    val leavePayloadProvider: (() -> ByteArray)? = null,
    val onPeerFavoritedUs: (
        (conversationID: String, senderNickname: String, isMutual: Boolean) -> Unit
    )? = null,
    /** The chat line about a favorite in the user's language; English without it. */
    val favoriteNotice: (
        (FavoriteControlMessage, peerName: String, weFavoriteThem: Boolean) -> String
    )? = null
)

/** Where one transport's mesh deliberately behaves differently from the others. */
class MeshPolicy(
    /** Publish no peers while the mesh is stopped, instead of the last known ones. */
    val hidePeersWhileInactive: Boolean = false,
    /** Start handshakes on the calling thread, so the session state is current on return. */
    val startHandshakesInline: Boolean = false,
    /** Reads links from the radio; without it the transport calls [MeshCore.setDirectConnection]. */
    val hasDirectLink: ((peerID: String) -> Boolean)? = null
)
