package com.bitchat.android.navigation

import androidx.navigation3.runtime.NavKey
import com.bitchat.android.onboarding.AppPhase
import kotlinx.serialization.Serializable

/**
 * Sealed hierarchy of every Navigation 3 destination in the phone client.
 * Sealed so codecs and exhaustiveness tests catch any newly added route at compile time.
 */
sealed interface AppRoute : NavKey

@Serializable
data object StartupErrorRoute : AppRoute

/** The First Hop welcome, once, on a fresh install. */
@Serializable
data object WelcomeRoute : AppRoute

@Serializable
data object ChatRoute : AppRoute

@Serializable
data object MeshPeerListRoute : AppRoute

/** The same page as [MeshPeerListRoute], opened where the people of the current channel are listed. */
@Serializable
data object PeopleRoute : AppRoute

/** A full page of one private chat: the chat itself, the overview behind its title, or its media. */
sealed interface ConversationRoute : AppRoute {
    val conversationID: String
}

@Serializable
data class PrivateChatRoute(override val conversationID: String) : ConversationRoute

@Serializable
data class ConversationInfoRoute(override val conversationID: String) : ConversationRoute

/** Every photo and file of a private chat. */
@Serializable
data class SharedMediaRoute(override val conversationID: String) : ConversationRoute

/** The mini apps that can be opened in a private chat. */
@Serializable
data class MiniAppsRoute(override val conversationID: String) : ConversationRoute

/** A mini app that someone in the chat has shared. */
@Serializable
data class MiniAppRoute(
    override val conversationID: String,
    /** The text of the invite, see [com.bitchat.android.model.MiniAppInvite]. */
    val invite: String,
    /** Sender ID of whoever sent the invite, or null if we did. */
    val host: String? = null
) : ConversationRoute

@Serializable
data object ProfileRoute : AppRoute

@Serializable
data object AboutRoute : AppRoute

@Serializable
data object DebugSettingsRoute : AppRoute

@Serializable
data object LocationChannelsRoute : AppRoute

@Serializable
data object PlaceFeedRoute : AppRoute

@Serializable
data object NoticesRoute : AppRoute

@Serializable
data class VerificationRoute(
    val peerID: String? = null,
    /** Opens on the camera instead of on our own code. */
    val scans: Boolean = false
) : AppRoute

@Serializable
data class FriendInviteRoute(
    val initialInput: String = "",
    val opensAddTab: Boolean = false
) : AppRoute

@Serializable
data class SecurityVerificationRoute(val conversationID: String) : AppRoute, SheetRoute

@Serializable
data class WalkieTalkieRoute(
    val peerID: String? = null,
    val meshPeerID: String? = null,
    val displayName: String? = null
) : AppRoute, SheetRoute

/**
 * Exhaustive, ProGuard-safe Bundle codec for [AppRoute] entries saved across process death.
 */
object AppRouteCodec {
    private const val SEP = "\u001F"

    fun encode(route: NavKey): String? = when (route) {
        StartupErrorRoute -> "startup_error"
        WelcomeRoute -> "welcome"
        ChatRoute -> "chat"
        MeshPeerListRoute -> "mesh_peer_list"
        PeopleRoute -> "people"
        is PrivateChatRoute -> "private_chat$SEP${route.conversationID}"
        is ConversationInfoRoute -> "conversation_info$SEP${route.conversationID}"
        is SharedMediaRoute -> "shared_media$SEP${route.conversationID}"
        is MiniAppsRoute -> "mini_apps$SEP${route.conversationID}"
        is MiniAppRoute -> "mini_app$SEP${route.conversationID}$SEP${route.invite}$SEP${route.host.orEmpty()}"
        ProfileRoute -> "profile"
        AboutRoute -> "about"
        DebugSettingsRoute -> "debug_settings"
        LocationChannelsRoute -> "location_channels"
        PlaceFeedRoute -> "place_feed"
        NoticesRoute -> "notices"
        is VerificationRoute -> "verification$SEP${route.peerID.orEmpty()}$SEP${if (route.scans) "scan" else ""}"
        is FriendInviteRoute ->
            "friend_invite$SEP${if (route.opensAddTab) "add" else "mine"}$SEP${route.initialInput}"
        is SecurityVerificationRoute -> "security_verification$SEP${route.conversationID}"
        is WalkieTalkieRoute -> if (route.peerID == null) {
            "walkie_talkie"
        } else {
            "walkie_talkie$SEP${route.peerID}$SEP${route.meshPeerID.orEmpty()}$SEP${route.displayName.orEmpty()}"
        }
        else -> null
    }

    fun decode(encoded: String): AppRoute? {
        val parts = encoded.split(SEP)
        return when (parts.firstOrNull()) {
            "startup_error" -> StartupErrorRoute
            "welcome" -> WelcomeRoute
            "chat" -> ChatRoute
            "mesh_peer_list" -> MeshPeerListRoute
            "people" -> PeopleRoute
            "private_chat" -> parts.getOrNull(1)?.takeIf(String::isNotEmpty)?.let(::PrivateChatRoute)
            "conversation_info" ->
                parts.getOrNull(1)?.takeIf(String::isNotEmpty)?.let(::ConversationInfoRoute)
            "shared_media" ->
                parts.getOrNull(1)?.takeIf(String::isNotEmpty)?.let(::SharedMediaRoute)
            "mini_apps" -> parts.getOrNull(1)?.takeIf(String::isNotEmpty)?.let(::MiniAppsRoute)
            "mini_app" -> {
                val conversationID = parts.getOrNull(1)?.takeIf(String::isNotEmpty)
                val invite = parts.getOrNull(2)?.takeIf(String::isNotEmpty)
                if (conversationID == null || invite == null) null
                else MiniAppRoute(conversationID, invite, parts.getOrNull(3)?.takeIf(String::isNotEmpty))
            }
            "profile" -> ProfileRoute
            "about" -> AboutRoute
            "debug_settings" -> DebugSettingsRoute
            "location_channels" -> LocationChannelsRoute
            "place_feed" -> PlaceFeedRoute
            "notices" -> NoticesRoute
            "verification" -> VerificationRoute(
                peerID = parts.getOrNull(1)?.takeIf(String::isNotEmpty),
                scans = parts.getOrNull(2) == "scan"
            )
            "friend_invite" -> FriendInviteRoute(
                initialInput = if (parts.size > 2) parts.drop(2).joinToString(SEP) else "",
                opensAddTab = parts.getOrNull(1) == "add"
            )
            "security_verification" ->
                parts.getOrNull(1)?.takeIf(String::isNotEmpty)?.let(::SecurityVerificationRoute)
            "walkie_talkie" -> {
                val peerID = parts.getOrNull(1)?.takeIf(String::isNotEmpty)
                if (peerID == null) {
                    WalkieTalkieRoute()
                } else {
                    WalkieTalkieRoute(
                        peerID = peerID,
                        meshPeerID = parts.getOrNull(2)?.takeIf(String::isNotEmpty) ?: peerID,
                        displayName = parts.getOrNull(3).orEmpty()
                    )
                }
            }
            else -> null
        }
    }
}

/**
 * Everyone starts in chat, before anything is granted; a fresh install after the welcome. Only a
 * failed start shows something else.
 */
fun rootRouteFor(phase: AppPhase, welcomeDue: Boolean = false): AppRoute = when {
    phase == AppPhase.INIT_FAILED -> StartupErrorRoute
    welcomeDue -> WelcomeRoute
    else -> ChatRoute
}
