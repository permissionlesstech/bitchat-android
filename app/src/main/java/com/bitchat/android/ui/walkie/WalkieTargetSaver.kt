package com.bitchat.android.ui.walkie

import androidx.compose.runtime.saveable.listSaver
import com.bitchat.android.features.walkie.WalkieTarget

/**
 * Saves the tuned channel as plain strings: `[]` for `#mesh`, `[conversationID, name]` for a group,
 * `[peerID, meshPeerID, name]` for a DM.
 */
internal val WalkieTargetSaver = listSaver<WalkieTarget, String>(
    save = { t ->
        when (t) {
            WalkieTarget.PublicMesh -> emptyList()
            is WalkieTarget.Direct -> listOf(t.peerID, t.meshPeerID, t.displayName)
            is WalkieTarget.Group -> listOf(t.conversationID, t.name)
        }
    },
    restore = { v ->
        when (v.size) {
            3 -> WalkieTarget.Direct(peerID = v[0], meshPeerID = v[1], displayName = v[2])
            2 -> WalkieTarget.Group(conversationID = v[0], name = v[1])
            else -> WalkieTarget.PublicMesh
        }
    }
)
