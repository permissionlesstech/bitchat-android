package com.bitchat.watch.navigation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.listSaver

/** Every place on the watch a person can be. */
sealed interface WearScreen {
    data object Chat : WearScreen
    data object People : WearScreen
    data object Nickname : WearScreen
    /** A private chat; with the conversation ID of a private group, the chat of that group. */
    data class Dm(val peerID: String) : WearScreen
    /** What stands behind a private chat's title: the person, or the group. */
    data class UserDetail(val peerID: String) : WearScreen
    data class CrewRadar(val conversationID: String) : WearScreen
    data class Verification(val peerID: String) : WearScreen
    data class TextInput(val peerID: String?) : WearScreen
    /** A private conversation's walkie-talkie; the mesh one is a page of the home screen. */
    data class Walkie(val peerID: String) : WearScreen
}

/** The screen showing now and the ones underneath it, saveable across process death. */
internal class WearNavigationState(
    initialScreen: WearScreen = WearScreen.Chat,
    initialBackStack: List<WearScreen> = emptyList()
) {
    private val backStack = mutableStateListOf<WearScreen>().apply {
        addAll(initialBackStack)
    }

    var screen by mutableStateOf(initialScreen)
        private set

    val canGoBack: Boolean
        get() = screen != WearScreen.Chat || backStack.isNotEmpty()

    /** The screen [goBack] lands on: what a swipe-to-dismiss reveals underneath. */
    val previousScreen: WearScreen?
        get() = if (screen is WearScreen.Dm) WearScreen.Chat else backStack.lastOrNull()

    fun navigate(to: WearScreen) {
        backStack.add(screen)
        screen = to
    }

    fun openChat() {
        backStack.clear()
        screen = WearScreen.Chat
    }

    fun openDmFromNotification(peerID: String) {
        backStack.clear()
        backStack.add(WearScreen.Chat)
        screen = WearScreen.Dm(peerID)
    }

    /** Back from the radar leads to the group's chat, as when it was opened from there. */
    fun openCrewRadarFromNotification(conversationID: String) {
        openDmFromNotification(conversationID)
        navigate(WearScreen.CrewRadar(conversationID))
    }

    fun goBack(): Boolean {
        if (screen is WearScreen.Dm) {
            openChat()
            return true
        }

        val previous = backStack.removeLastOrNull() ?: return false
        screen = previous
        return true
    }

    internal fun toSavedStateValues(): List<String> {
        return buildList {
            add(SAVED_STATE_VERSION)
            (listOf(screen) + backStack).forEach { savedScreen ->
                val (type, peerID) = encodeScreen(savedScreen)
                add(type)
                add(peerID)
            }
        }
    }

    companion object {
        private const val SAVED_STATE_VERSION = "1"

        val Saver = listSaver<WearNavigationState, String>(
            save = { it.toSavedStateValues() },
            restore = ::restore
        )

        internal fun restore(values: List<String>): WearNavigationState? {
            if (
                values.firstOrNull() != SAVED_STATE_VERSION ||
                values.size < 3 ||
                (values.size - 1) % 2 != 0
            ) {
                return null
            }

            val screens = mutableListOf<WearScreen>()
            var index = 1
            while (index < values.size) {
                val restoredScreen = decodeScreen(
                    type = values[index],
                    peerID = values[index + 1]
                ) ?: return null
                screens += restoredScreen
                index += 2
            }
            return WearNavigationState(
                initialScreen = screens.first(),
                initialBackStack = screens.drop(1)
            )
        }

        /** Bundle-safe identity for saveable state and transition keys. */
        internal fun keyOf(screen: WearScreen): String =
            encodeScreen(screen).let { (type, peerID) -> "$type:$peerID" }

        private fun encodeScreen(screen: WearScreen): Pair<String, String> = when (screen) {
            WearScreen.Chat -> "chat" to ""
            WearScreen.People -> "people" to ""
            WearScreen.Nickname -> "nickname" to ""
            is WearScreen.Dm -> "dm" to screen.peerID
            is WearScreen.UserDetail -> "user_detail" to screen.peerID
            is WearScreen.Verification -> "verification" to screen.peerID
            is WearScreen.TextInput -> screen.peerID?.let { "text_dm" to it }
                ?: ("text_public" to "")
            is WearScreen.Walkie -> "walkie" to screen.peerID
            is WearScreen.CrewRadar -> "crew_radar" to screen.conversationID
        }

        private fun decodeScreen(type: String, peerID: String): WearScreen? = when (type) {
            "chat" -> WearScreen.Chat
            "people" -> WearScreen.People
            "nickname" -> WearScreen.Nickname
            "dm" -> peerID.takeIf(String::isNotBlank)?.let(WearScreen::Dm)
            "user_detail" -> peerID
                .takeIf(String::isNotBlank)
                ?.let(WearScreen::UserDetail)
            "verification" -> peerID
                .takeIf(String::isNotBlank)
                ?.let(WearScreen::Verification)
            "text_dm" -> peerID.takeIf(String::isNotBlank)?.let(WearScreen::TextInput)
            "text_public" -> WearScreen.TextInput(null)
            "walkie" -> peerID.takeIf(String::isNotBlank)?.let(WearScreen::Walkie)
            "crew_radar" -> peerID.takeIf(String::isNotBlank)?.let(WearScreen::CrewRadar)
            else -> null
        }
    }
}
