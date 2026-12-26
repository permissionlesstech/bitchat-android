package com.bitchat.android.navigation

import com.bitchat.android.features.walkie.WalkieTarget
import com.bitchat.android.groups.GroupIds

internal fun WalkieTarget.toRoute(): WalkieTalkieRoute = when (this) {
    WalkieTarget.PublicMesh -> WalkieTalkieRoute()
    is WalkieTarget.Direct -> WalkieTalkieRoute(peerID, meshPeerID, displayName)
    is WalkieTarget.Group -> WalkieTalkieRoute(peerID = conversationID, displayName = name)
}

internal fun WalkieTalkieRoute.toWalkieTarget(): WalkieTarget = when {
    peerID == null -> WalkieTarget.PublicMesh
    GroupIds.isGroup(peerID) -> WalkieTarget.Group(peerID, displayName.orEmpty())
    else -> WalkieTarget.Direct(peerID, meshPeerID ?: peerID, displayName.orEmpty())
}
