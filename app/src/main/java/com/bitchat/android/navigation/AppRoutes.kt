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

@Serializable
data object ChatRoute : AppRoute

@Serializable
data object MeshPeerListRoute : AppRoute

@Serializable
data class PrivateChatRoute(val conversationID: String) : AppRoute

@Serializable
data object AboutRoute : AppRoute

@Serializable
data object DebugSettingsRoute : AppRoute

@Serializable
data object LocationChannelsRoute : AppRoute

@Serializable
data object PlaceFeedRoute : AppRoute

@Serializable
data class VerificationRoute(val peerID: String? = null) : AppRoute

@Serializable
data class ChatUserRoute(
    val nickname: String,
    val messageID: String? = null
) : AppRoute, SheetRoute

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
        ChatRoute -> "chat"
        MeshPeerListRoute -> "mesh_peer_list"
        is PrivateChatRoute -> "private_chat$SEP${route.conversationID}"
        AboutRoute -> "about"
        DebugSettingsRoute -> "debug_settings"
        LocationChannelsRoute -> "location_channels"
        PlaceFeedRoute -> "place_feed"
        is VerificationRoute -> "verification$SEP${route.peerID.orEmpty()}"
        is ChatUserRoute -> "chat_user$SEP${route.nickname}$SEP${route.messageID.orEmpty()}"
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
            "chat" -> ChatRoute
            "mesh_peer_list" -> MeshPeerListRoute
            "private_chat" -> parts.getOrNull(1)?.takeIf(String::isNotEmpty)?.let(::PrivateChatRoute)
            "about" -> AboutRoute
            "debug_settings" -> DebugSettingsRoute
            "location_channels" -> LocationChannelsRoute
            "place_feed" -> PlaceFeedRoute
            "verification" -> VerificationRoute(parts.getOrNull(1)?.takeIf(String::isNotEmpty))
            "chat_user" -> parts.getOrNull(1)?.takeIf(String::isNotEmpty)?.let { nick ->
                ChatUserRoute(nick, parts.getOrNull(2)?.takeIf(String::isNotEmpty))
            }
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

/** Everyone starts in chat, before anything is granted; only a failed start shows something else. */
fun rootRouteFor(phase: AppPhase): AppRoute =
    if (phase == AppPhase.INIT_FAILED) StartupErrorRoute else ChatRoute
