package com.bitchat.watch.navigation

/** Where a launch from outside the app, such as a notification tap, should land. */
internal sealed interface WearLaunchTarget {
    data object Chat : WearLaunchTarget
    data class Dm(val peerID: String) : WearLaunchTarget
    data class CrewRadar(val conversationID: String) : WearLaunchTarget
}

internal data class WearLaunchRequest(
    val id: Long,
    val target: WearLaunchTarget
)

internal fun WearLaunchRequest.toSavedStateValues(): ArrayList<String> {
    val (type, peerID) = when (val launchTarget = target) {
        WearLaunchTarget.Chat -> "chat" to ""
        is WearLaunchTarget.Dm -> "dm" to launchTarget.peerID
        is WearLaunchTarget.CrewRadar -> "crew_radar" to launchTarget.conversationID
    }
    return arrayListOf(id.toString(), type, peerID)
}

internal fun restoreWearLaunchRequest(values: List<String>?): WearLaunchRequest? {
    if (values?.size != 3) return null
    val id = values[0].toLongOrNull()?.takeIf { it > 0L } ?: return null
    val target = when (values[1]) {
        "chat" -> WearLaunchTarget.Chat
        "dm" -> values[2]
            .takeIf(String::isNotBlank)
            ?.let(WearLaunchTarget::Dm)
            ?: return null
        "crew_radar" -> values[2]
            .takeIf(String::isNotBlank)
            ?.let(WearLaunchTarget::CrewRadar)
            ?: return null
        else -> return null
    }
    return WearLaunchRequest(id = id, target = target)
}
