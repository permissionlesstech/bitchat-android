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
data object OnboardingRoute : AppRoute

@Serializable
data object ChatRoute : AppRoute

@Serializable
data object MeshPeerListRoute : AppRoute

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
data class VerificationRoute(
    val peerID: String? = null,
    /** Opens on the camera instead of on our own code. */
    val scans: Boolean = false
) : AppRoute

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
        OnboardingRoute -> "onboarding"
        ChatRoute -> "chat"
        MeshPeerListRoute -> "mesh_peer_list"
        is PrivateChatRoute -> "private_chat$SEP${route.conversationID}"
        is ConversationInfoRoute -> "conversation_info$SEP${route.conversationID}"
        is SharedMediaRoute -> "shared_media$SEP${route.conversationID}"
        ProfileRoute -> "profile"
        AboutRoute -> "about"
        DebugSettingsRoute -> "debug_settings"
        LocationChannelsRoute -> "location_channels"
        PlaceFeedRoute -> "place_feed"
        is VerificationRoute -> "verification$SEP${route.peerID.orEmpty()}$SEP${if (route.scans) "scan" else ""}"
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
            "onboarding" -> OnboardingRoute
            "chat" -> ChatRoute
            "mesh_peer_list" -> MeshPeerListRoute
            "private_chat" -> parts.getOrNull(1)?.takeIf(String::isNotEmpty)?.let(::PrivateChatRoute)
            "conversation_info" ->
                parts.getOrNull(1)?.takeIf(String::isNotEmpty)?.let(::ConversationInfoRoute)
            "shared_media" ->
                parts.getOrNull(1)?.takeIf(String::isNotEmpty)?.let(::SharedMediaRoute)
            "profile" -> ProfileRoute
            "about" -> AboutRoute
            "debug_settings" -> DebugSettingsRoute
            "location_channels" -> LocationChannelsRoute
            "place_feed" -> PlaceFeedRoute
            "verification" -> VerificationRoute(
                peerID = parts.getOrNull(1)?.takeIf(String::isNotEmpty),
                scans = parts.getOrNull(2) == "scan"
            )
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

/**
 * Pure root-destination policy for [AppPhase].
 *
 * Returning users stay on [ChatRoute] during brief `CHECKING`/`INITIALIZING` transitions instead
 * of flashing an onboarding spinner, whereas first-time users and explicit error retries show
 * [OnboardingRoute].
 */
fun rootRouteFor(
    phase: AppPhase,
    firstLaunch: Boolean,
    retrying: Boolean
): AppRoute = when (phase) {
    AppPhase.READY -> ChatRoute
    AppPhase.ONBOARDING,
    AppPhase.INIT_FAILED -> OnboardingRoute
    AppPhase.CHECKING,
    AppPhase.INITIALIZING -> if (firstLaunch || retrying) OnboardingRoute else ChatRoute
}
