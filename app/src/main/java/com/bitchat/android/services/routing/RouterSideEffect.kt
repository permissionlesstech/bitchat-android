package com.bitchat.android.services.routing

import com.bitchat.android.mesh.MeshService

/** What the router does once it has released its monitor: sending, handshakes and status updates. */
internal sealed interface RouterSideEffect {
    val guard: DispatchGuard

    data class SendGeohashNostr(
        val content: String,
        val recipientHex: String,
        val messageID: String,
        val sourceGeohash: String,
        override val guard: DispatchGuard
    ) : RouterSideEffect

    data class SendMesh(
        val service: MeshService,
        val content: String,
        val target: String,
        val nickname: String,
        val messageID: String,
        override val guard: DispatchGuard
    ) : RouterSideEffect

    data class SendStandardNip17(
        val route: NostrRoute.StandardNip17Plaintext,
        val content: String,
        val nickname: String,
        val messageID: String,
        override val guard: DispatchGuard
    ) : RouterSideEffect

    data class SendBitChatNostr(
        val content: String,
        val target: String,
        val nickname: String,
        val messageID: String,
        override val guard: DispatchGuard
    ) : RouterSideEffect

    data class SendAccountNostr(
        val content: String,
        val accountPubkeyHex: String,
        val messageID: String,
        override val guard: DispatchGuard
    ) : RouterSideEffect

    data class KickHandshake(
        val service: MeshService,
        val meshTarget: String,
        override val guard: DispatchGuard
    ) : RouterSideEffect

    data class NotifySent(
        val messageID: String,
        override val guard: DispatchGuard
    ) : RouterSideEffect

    data class NotifyExpired(
        val messageID: String,
        override val guard: DispatchGuard
    ) : RouterSideEffect
}
