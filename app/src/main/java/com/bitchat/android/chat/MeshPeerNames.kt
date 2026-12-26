package com.bitchat.android.chat

import com.bitchat.android.mesh.MeshService

/** The one nearby peer who goes by [nickname], if there is exactly one. */
internal fun getPeerIDForNickname(nickname: String, meshService: MeshService): String? {
    return uniquePeerIDForNickname(nickname, meshService.getPeerNicknames())
}

/** The nickname of a nearby peer, or [peerID] itself when it is not known. */
internal fun getPeerNickname(peerID: String, meshService: MeshService): String {
    return meshService.getPeerNicknames()[peerID] ?: peerID
}
